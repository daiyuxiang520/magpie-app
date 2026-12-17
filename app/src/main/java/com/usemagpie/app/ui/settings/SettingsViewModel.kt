package com.usemagpie.app.ui.settings

import android.app.Application
import android.net.Uri
import java.io.File
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.usemagpie.app.core.GatewayKeys
import com.usemagpie.app.core.GatewayManager
import com.usemagpie.app.core.GatewayService
import com.usemagpie.app.core.GatewayUpdater
import com.usemagpie.app.core.Settings
import com.usemagpie.app.core.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = Settings.get(app)
    val state: StateFlow<Settings.Snapshot> = settings.state

    /** 当前已装包的 versionCode / versionName，运行时读，避免和 build.gradle.kts 抄不同步 */
    val installedCode: Int

    val installedName: String

    init {
        val pi = app.packageManager.getPackageInfo(app.packageName, 0)
        @Suppress("DEPRECATION")
        val code = pi.versionCode
        installedCode = code
        installedName = pi.versionName ?: ""
    }

    private val _update = MutableStateFlow<UpdateChecker.Result?>(null)
    /** 最近一次检查更新的结果（含 checkedAt / error / hasUpdate） */
    val update: StateFlow<UpdateChecker.Result?> = _update.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    // ---- 网关密钥 ----
    private val _keys = MutableStateFlow<List<GatewayKeys.Key>>(emptyList())
    val keys: StateFlow<List<GatewayKeys.Key>> = _keys.asStateFlow()

    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing.asStateFlow()

    private val _testResult = MutableStateFlow<GatewayKeys.TestResult?>(null)
    val testResult: StateFlow<GatewayKeys.TestResult?> = _testResult.asStateFlow()

    init { refreshKeys() }

    // ---- 网关运行版本（只读展示，SettingsScreen 的「网关版本」行用）----
    private val _gwVersion = MutableStateFlow<String?>(null)
    /** 当前运行中网关的版本（GET gatewayPort 读 version）；读不到 = null（展示回退到内置版本）。 */
    val gwVersion: StateFlow<String?> = _gwVersion.asStateFlow()

    /** 重新读取运行中网关的版本。IO 线程 + runCatching，读不到就回落 null，绝不阻塞/崩。 */
    fun refreshGatewayVersion() {
        viewModelScope.launch {
            _gwVersion.value = withContext(Dispatchers.IO) {
                runCatching { GatewayManager.get(getApplication()).gatewayVersion() }.getOrNull()
            }
        }
    }

    init { refreshGatewayVersion() }

    // ---- 网关（二进制）单独更新 ----
    private val _gwCheck = MutableStateFlow<GatewayUpdater.CheckResult?>(null)
    val gwCheck: StateFlow<GatewayUpdater.CheckResult?> = _gwCheck.asStateFlow()

    private val _gwChecking = MutableStateFlow(false)
    val gwChecking: StateFlow<Boolean> = _gwChecking.asStateFlow()

    private val _gwProgress = MutableStateFlow<Int?>(null)
    val gwProgress: StateFlow<Int?> = _gwProgress.asStateFlow()

    private val _gwError = MutableStateFlow<String?>(null)
    val gwError: StateFlow<String?> = _gwError.asStateFlow()

    fun checkGateway() {
        if (_gwChecking.value) return
        viewModelScope.launch {
            _gwChecking.value = true
            _gwError.value = null
            _gwCheck.value = withContext(Dispatchers.IO) { GatewayUpdater.check(getApplication()) }
            _gwChecking.value = false
        }
    }

    fun updateGateway() {
        val rel = _gwCheck.value?.release ?: return
        if (_gwProgress.value != null) return
        viewModelScope.launch {
            _gwProgress.value = 0
            _gwError.value = null
            val err = withContext(Dispatchers.IO) {
                GatewayUpdater.download(getApplication(), rel) { p -> _gwProgress.value = p }
            }
            _gwProgress.value = null
            if (err != null) {
                _gwError.value = err
            } else {
                _gwCheck.value = _gwCheck.value?.copy(current = rel.version, hasUpdate = false)
                // 必须走 restart：start() 在进程存活时直接 return，新二进制不会被启用
                withContext(Dispatchers.IO) {
                    GatewayManager.get(getApplication()).restart()
                }
            }
        }
    }

    /** 从本地文件导入网关二进制（SAF 选择；无需代理/联网）。 */
    fun importGateway(uri: Uri) {
        viewModelScope.launch {
            val err = withContext(Dispatchers.IO) {
                runCatching {
                    val ctx = getApplication<Application>()
                    val dir = GatewayUpdater.binDir(ctx)
                    val tmp = File(dir, "magpie.import")
                    ctx.contentResolver.openInputStream(uri)?.use { ins ->
                        tmp.outputStream().use { out -> ins.copyTo(out) }
                    } ?: return@runCatching "无法读取该文件"
                    if (tmp.length() < 1024 * 1024) return@runCatching "文件过小（${tmp.length()} 字节），不是网关二进制"
                    val target = GatewayUpdater.binFile(ctx)
                    runCatching { target.delete() }
                    if (!tmp.renameTo(target)) return@runCatching "写入失败"
                    runCatching { target.setExecutable(true, false) }
                    val ver = _gwCheck.value?.release?.version?.ifBlank { "imported" } ?: "imported"
                    File(dir, "version.txt").writeText(ver)
                    null
                }.getOrElse { it.message ?: it.javaClass.simpleName }
            }
            if (err != null) _gwError.value = err
            else {
                _gwError.value = null
                withContext(Dispatchers.IO) { GatewayManager.get(getApplication()).restart() }
            }
        }
    }

    fun revertGateway() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                GatewayUpdater.revert(getApplication())
                GatewayManager.get(getApplication()).restart()
            }
            _gwCheck.value = null
        }
    }

    fun setPanelPort(p: Int) = settings.setPanelPort(p)
    fun setGatewayPort(p: Int) = settings.setGatewayPort(p)
    fun setDailyReqLimit(v: Int) = settings.setDailyReqLimit(v)
    fun setDailyFailLimit(v: Int) = settings.setDailyFailLimit(v)
    fun setAutoStart(b: Boolean) = settings.setAutoStart(b)
    fun setAllowLan(b: Boolean) = settings.setAllowLan(b)

    /** 重置面板 key 后必须重启网关，否则运行中的 magpie 仍认旧 key，面板会拒绝登录。 */
    fun regenWeb(): String {
        val k = settings.regenerateWebKey()
        // 重启丢后台：restart() 里有 600ms 端口释放等待，不能占主线程
        GatewayManager.get(getApplication()).restartAsync()
        return k
    }
    fun panelUrl(): String = settings.panelUrl
    fun setGatewayKey(k: String) = settings.setGatewayKey(k)

    fun refreshKeys() {
        _keys.value = GatewayKeys.read(getApplication())
    }

    /** 一键把面板里第一条密钥填进设置（用户从面板复制后也可手填）。 */
    fun useFirstKey() {
        val k = _keys.value.firstOrNull() ?: return
        settings.setGatewayKey(k.secret)
    }

    fun testKey(key: String) {
        if (_testing.value) return
        viewModelScope.launch {
            _testing.value = true
            val r = withContext(Dispatchers.IO) {
                GatewayKeys.test(settings.state.value.gatewayPort, key)
            }
            _testResult.value = r
            _testing.value = false
        }
    }

    /** 改更新源。空串会被 core 层当作「未配置」，这里兜到默认源。 */
    fun setFeedUrl(u: String) {
        val v = u.trim().ifBlank { UpdateChecker.DEFAULT_FEED }
        settings.setFeedUrl(v)
        checkNow()
    }

    /** 立即检查一次，不重启网关、不动下载状态 */
    fun checkNow() {
        if (_checking.value) return
        // 没配更新源就不发请求：否则只会拿到「未配置更新源」的失败结果
        if (settings.state.value.feedUrl.isBlank()) return
        viewModelScope.launch {
            _checking.value = true
            val r = UpdateChecker.check(settings.state.value.feedUrl, installedCode, installedName)
            _update.value = r
            _checking.value = false
        }
    }
}
