package com.usemagpie.app.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.usemagpie.app.R
import com.usemagpie.app.core.ApkInstaller
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.GatewayKeys
import com.usemagpie.app.core.GatewayManager
import com.usemagpie.app.core.GatewayService
import com.usemagpie.app.core.GatewayStatus
import com.usemagpie.app.core.Providers
import com.usemagpie.app.core.Settings
import com.usemagpie.app.core.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class HomeUi(
    val status: GatewayStatus = GatewayStatus(),
    val panelReachable: Boolean = false,
    val gatewayReachable: Boolean = false,
    val providerCount: Int = 0,
    val version: String = "",
    val busy: Boolean = false,
    val update: UpdateChecker.Result? = null,
    val checkingUpdate: Boolean = false,
    val installedCode: Int = 0,
    /** 首屏快照是否已经回过一次。false 时 UI 显示「读取中」，而不是错误地显示「已停止」。 */
    val loaded: Boolean = false,
    /** 今日请求数（增量统计 usage.jsonl），-1 表示还算不出来 */
    val todayReq: Int = -1,
    /** 今日非 2xx 次数 */
    val todayFail: Int = 0,
    /** null 表示当前没在下载；0..100 为下载进度 */
    val downloadProgress: Int? = null,
    /** 下载/安装失败原因，非 null 时卡片上红字提示 */
    val downloadError: String? = null,
    /** magpie 面板里创建的网关密钥（给各 Agent 用） */
    val gatewayKey: String = "",
    /** 接入地址，如 http://<手机IP>:3425/v1 */
    val gatewayBaseUrl: String = "",
    /**
     * 构建时是否注入了更新源（BuildConfig.FEED_URL）。
     * 没注入时（开源/自建包）不显示「检查更新」，也不弹「未配置更新源」——
     * 那个按钮点了永远是这个提示，纯噪音。
     */
    val hasFeed: Boolean = false,
)

class HomeViewModel(app: Application) : AndroidViewModel(app) {

    private val gm = GatewayManager.get(app)
    private val settings = Settings.get(app)

    /** 当前装着的这个包的真实 versionCode / versionName（运行时读 PackageInfo） */
    private val installed: Pair<Int, String> = runCatching {
        val pi = app.packageManager.getPackageInfo(app.packageName, 0)
        @Suppress("DEPRECATION") val code = pi.versionCode
        code to (pi.versionName ?: "")
    }.getOrDefault(0 to "")

    private val _ui = MutableStateFlow(
        HomeUi(version = installed.second, installedCode = installed.first)
    )
    val ui: StateFlow<HomeUi> = _ui.asStateFlow()

    /** 串行化刷新：轮询循环和「启动/停止/重启」会同时要快照，避免两个探测互相踩。 */
    private val refreshLock = Mutex()

    /** 首页可见时的轮询任务。切后台（STOPPED）就取消，回前台再起，避免后台空转耗电。 */
    private var pollJob: Job? = null

    init {
        viewModelScope.launch {
            gm.status.collect { st -> _ui.value = _ui.value.copy(status = st) }
        }
        // 启动后立刻查一次上游版本，之后每 6 小时一次（低频，与可见性无关，保留常驻）。
        // 没有更新源时整段不启动：否则每 6 小时醒一次去失败一次，还会在首页弹「未配置更新源」。
        if (settings.state.value.feedUrl.isNotBlank()) {
            viewModelScope.launch {
                delay(1200)
                while (isActive) {
                    checkUpdate()
                    delay(6 * 60 * 60 * 1000L)
                }
            }
        }
    }

    /**
     * 开始首页轮询（仅在页面 RESUMED 时由 UI 调用）。
     * 原来这段是 init 里的 `while(isActive){ refresh(); delay(2500) }`，ViewModel 活多久就转多久——
     * 切到后台、息屏、进别的 App 都照样每 2.5s 探测两个端口 + 读磁盘，是纯粹的耗电。
     */
    fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = viewModelScope.launch {
            refresh() // 回到前台先立刻刷一次
            var idle = 0
            var prevSig = ""
            while (isActive) {
                // 自适应节奏：状态一直在变（启动/重启/请求涌入）就快速轮询，
                // 稳定下来就逐步拉长到 10 秒。原来固定 2.5s，稳定时每轮仍要做
                // 2 次 socket 探测 + 4 次文件读，属于纯耗电。
                delay(pollDelay(idle))
                val sig = refreshNow()
                if (sig == prevSig) idle++ else { idle = 0; prevSig = sig }
            }
        }
    }

    /** 按「连续多少轮没变化」挑轮询间隔。 */
    private fun pollDelay(idle: Int): Long = when {
        idle < 2 -> POLL_FAST_MS
        idle < 6 -> POLL_MID_MS
        else -> POLL_IDLE_MS
    }

    /** 停止轮询（页面离开 RESUMED 时调用）。已经取消过的重复调用是空操作。 */
    fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    fun checkUpdate() {
        // 没有更新源就直接不做事（按钮在 UI 层也已隐藏），避免无谓的网络与状态抖动
        if (settings.state.value.feedUrl.isBlank()) return
        viewModelScope.launch {
            _ui.value = _ui.value.copy(checkingUpdate = true)
            val app = getApplication<Application>()
            val pi = app.packageManager.getPackageInfo(app.packageName, 0)
            @Suppress("DEPRECATION")
            val code = pi.versionCode
            val name = pi.versionName ?: ""
            val r = UpdateChecker.check(settings.state.value.feedUrl, code, name)
            _ui.value = _ui.value.copy(
                update = r,
                checkingUpdate = false,
                version = name,
                installedCode = code,
            )
        }
    }

    /**
     * 刷新首页快照。**不阻塞调用线程**：探测端口（各 700ms 超时）、读 provider 列表、
     * 读密钥文件、增量统计今日用量全部在 Dispatchers.IO 上并发跑，结果再回填 StateFlow。
     * 旧实现是在主线程顺序跑 probePanel(700) + probeGateway(700) + 磁盘读，单次最长卡 1.4s，
     * 表现为首页掉帧、按钮点下三四帧才有反应。
     */
    fun refresh() {
        viewModelScope.launch { refreshNow() }
    }

    /**
     * 等一次完整刷新（启动/停止后要拿到新状态）。
     * 返回一个「状态签名」：调用方用它判断这一轮有没有变化（首页据此调整轮询间隔）。
     */
    suspend fun refreshNow(): String {
        val snap = refreshLock.withLock { loadSnapshot() }
        applySnapshot(snap)
        return "${snap.panel}|${snap.gateway}|${snap.status.running}|${snap.today.req}|${snap.today.fail}|${snap.providers}"
    }

    private data class Snapshot(
        val panel: Boolean,
        val gateway: Boolean,
        val providers: Int,
        val status: GatewayStatus,
        val key: String,
        val baseUrl: String,
        val today: TodayUsage.Today,
    )

    private suspend fun loadSnapshot(): Snapshot = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        val s = settings.state.value
        coroutineScope {
            val panel = async { runCatching { gm.probePanel(PROBE_MS) }.getOrDefault(false) }
            val gateway = async { runCatching { gm.probeGateway(PROBE_MS) }.getOrDefault(false) }
            val providers = async { runCatching { Providers.list(app).size }.getOrDefault(0) }
            val today = async { runCatching { TodayUsage.read(app) }.getOrDefault(TodayUsage.Today(0, 0)) }
            val key = async {
                runCatching { GatewayKeys.read(app).firstOrNull()?.secret ?: s.gatewayKey }
                    .getOrDefault(s.gatewayKey)
            }
            val ip = async {
                runCatching { GatewayKeys.localIPv4() }.getOrNull() ?: AppStrings.g(R.string.home_phone_ip_placeholder)
            }
            runCatching { gm.refreshUptime() }
            Snapshot(
                panel = panel.await(),
                gateway = gateway.await(),
                providers = providers.await(),
                status = gm.status.value,
                key = key.await(),
                baseUrl = "http://${ip.await()}:${s.gatewayPort}/v1",
                today = today.await(),
            )
        }
    }

    private fun applySnapshot(snap: Snapshot) {
        _ui.value = _ui.value.copy(
            panelReachable = snap.panel,
            gatewayReachable = snap.gateway,
            providerCount = snap.providers,
            status = snap.status,
            gatewayKey = snap.key,
            gatewayBaseUrl = snap.baseUrl,
            todayReq = snap.today.req,
            todayFail = snap.today.fail,
            loaded = true,
            hasFeed = settings.state.value.feedUrl.isNotBlank(),
        )
    }

    fun start() {
        _ui.value = _ui.value.copy(busy = true)
        GatewayService.start(getApplication())
        viewModelScope.launch {
            delay(1500)
            refreshNow()
            _ui.value = _ui.value.copy(busy = false)
        }
    }

    fun stop() {
        _ui.value = _ui.value.copy(busy = true)
        GatewayService.stop(getApplication())
        viewModelScope.launch {
            delay(1200)
            refreshNow()
            _ui.value = _ui.value.copy(busy = false)
        }
    }

    fun restart() {
        _ui.value = _ui.value.copy(busy = true)
        viewModelScope.launch {
            withContext(Dispatchers.IO) { gm.restart() }
            delay(1800)
            refreshNow()
            _ui.value = _ui.value.copy(busy = false)
        }
    }

    /**
     * 点「立即更新」的完整流程：
     * 1) 先看有没有安装未知来源应用的权限，没有就跳系统授权页并给提示；
     * 2) 协程里下载（进度回写到 downloadProgress）；
     * 3) 下载 + sha256 校验通过后交给系统安装器。
     */
    fun startDownload() {
        val cur = _ui.value
        val r = cur.update ?: return
        if (!r.hasUpdate) return
        if (cur.downloadProgress != null) return // 正在下载，忽略重复点击
        val app = getApplication<Application>()

        if (!ApkInstaller.canInstall(app)) {
            ApkInstaller.requestInstallPermission(app)
            _ui.value = cur.copy(
                downloadError = AppStrings.g(R.string.home_error_install_permission),
            )
            return
        }

        val feed = r.feed
        if (feed == null || feed.apkUrl.isBlank()) {
            _ui.value = cur.copy(downloadError = AppStrings.g(R.string.home_error_no_apk_url))
            return
        }

        viewModelScope.launch {
            _ui.value = _ui.value.copy(downloadProgress = 0, downloadError = null)
            val res = ApkInstaller.download(app, feed.apkUrl, feed.sha256) { p ->
                _ui.value = _ui.value.copy(downloadProgress = p)
            }
            res.onSuccess { apk ->
                _ui.value = _ui.value.copy(downloadProgress = 100, downloadError = null)
                runCatching { ApkInstaller.install(app, apk) }.onFailure { e ->
                    _ui.value = _ui.value.copy(
                        downloadProgress = null,
                        downloadError = AppStrings.g(R.string.home_error_installer, e.message ?: e.javaClass.simpleName),
                    )
                }
            }.onFailure { e ->
                _ui.value = _ui.value.copy(
                    downloadProgress = null,
                    downloadError = e.message ?: AppStrings.g(R.string.home_error_download),
                )
            }
        }
    }

    /** 用户不想升级时把卡片关掉 */
    fun dismissUpdate() {
        _ui.value = _ui.value.copy(update = null, downloadProgress = null, downloadError = null)
    }

    fun panelUrl(): String = settings.panelUrl
    fun installInfo(): String = gm.installInfo()

    private companion object {
        /** 首页可见时的刷新间隔。只在 RESUMED 生效，后台不跑。 */
        /** 有变化时的快速节奏（启动/停止/重启、请求涌入）。 */
        const val POLL_FAST_MS = 1500L

        /** 连续 2 轮没变化后的节奏。 */
        const val POLL_MID_MS = 4000L

        /** 连续 6 轮（约 20 秒）都没变化后的节奏。 */
        const val POLL_IDLE_MS = 10_000L

        /** 回环 socket 连接正常 <5ms；300ms 足够，别用 700ms 让每轮最多白等这么久。 */
        const val PROBE_MS = 300
    }
}
