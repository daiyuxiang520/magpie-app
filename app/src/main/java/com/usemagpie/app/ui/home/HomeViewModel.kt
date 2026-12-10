package com.usemagpie.app.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.usemagpie.app.core.ApkInstaller
import com.usemagpie.app.core.GatewayKeys
import com.usemagpie.app.core.GatewayManager
import com.usemagpie.app.core.GatewayService
import com.usemagpie.app.core.GatewayStatus
import com.usemagpie.app.core.Providers
import com.usemagpie.app.core.Settings
import com.usemagpie.app.core.UpdateChecker
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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
    /** null 表示当前没在下载；0..100 为下载进度 */
    val downloadProgress: Int? = null,
    /** 下载/安装失败原因，非 null 时卡片上红字提示 */
    val downloadError: String? = null,
    /** magpie 面板里创建的网关密钥（给 DSH Go 等 Agent 用） */
    val gatewayKey: String = "",
    /** 接入地址，如 http://<手机IP>:3425/v1 */
    val gatewayBaseUrl: String = "",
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

    init {
        viewModelScope.launch {
            gm.status.collect { st -> _ui.value = _ui.value.copy(status = st) }
        }
        viewModelScope.launch {
            while (isActive) {
                refresh()
                delay(2500)
            }
        }
        // 启动后立刻查一次上游版本，之后每 6 小时一次
        viewModelScope.launch {
            delay(1200)
            while (isActive) {
                checkUpdate()
                delay(6 * 60 * 60 * 1000L)
            }
        }
    }

    fun checkUpdate() {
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

    fun refresh() {
        val app = getApplication<Application>()
        gm.refreshUptime()
        val s = settings.state.value
        val key = GatewayKeys.read(app).firstOrNull()?.secret ?: s.gatewayKey
        val ip = GatewayKeys.localIPv4()
        _ui.value = _ui.value.copy(
            panelReachable = gm.probePanel(700),
            gatewayReachable = gm.probeGateway(700),
            providerCount = Providers.list(app).size,
            status = gm.status.value,
            gatewayKey = key,
            gatewayBaseUrl = "http://${ip ?: "<手机IP>"}:${s.gatewayPort}/v1",
        )
    }

    fun start() {
        _ui.value = _ui.value.copy(busy = true)
        GatewayService.start(getApplication())
        viewModelScope.launch { delay(1500); refresh(); _ui.value = _ui.value.copy(busy = false) }
    }

    fun stop() {
        _ui.value = _ui.value.copy(busy = true)
        GatewayService.stop(getApplication())
        viewModelScope.launch { delay(1200); refresh(); _ui.value = _ui.value.copy(busy = false) }
    }

    fun restart() {
        _ui.value = _ui.value.copy(busy = true)
        viewModelScope.launch {
            gm.restart(); delay(1800); refresh(); _ui.value = _ui.value.copy(busy = false)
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
                downloadError = "首次安装需要在系统里允许「安装未知应用」，授权后回到本页再点一次「立即更新」",
            )
            return
        }

        val feed = r.feed
        if (feed == null || feed.apkUrl.isBlank()) {
            _ui.value = cur.copy(downloadError = "更新源没有给出 apkUrl，无法下载")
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
                        downloadError = "唤起系统安装器失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }.onFailure { e ->
                _ui.value = _ui.value.copy(
                    downloadProgress = null,
                    downloadError = e.message ?: "下载失败",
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
}