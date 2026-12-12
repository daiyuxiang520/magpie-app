package com.usemagpie.app.core

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.TimeZone

/**
 * 托管 magpie 原生网关进程。
 * 启动方式沿用 WorkBuddy2API 的已验证做法：
 *  1) 直接执行 nativeLibraryDir/libmagpie.so；
 *  2) 若不可执行（SELinux/挂载限制），回退 /system/bin/linker64 <bin>。
 * 环境：HOME=filesDir/gateway（magpie 在此落 .config/.cache），TMPDIR=cacheDir，TZ=系统时区。
 */
class GatewayManager private constructor(private val app: Context) {

    private val settings = Settings.get(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow(GatewayStatus())
    val status: StateFlow<GatewayStatus> = _status.asStateFlow()

    private var process: Process? = null
    private var readerJob: Job? = null
    private var startAt = 0L

    /** 当前进程启动时使用的面板 key；与设置里的 key 不一致说明需要重启。 */
    @Volatile private var launchedWebKey: String = ""

    val workDir: File get() = File(app.filesDir, "gateway").apply { mkdirs() }

    fun configDir(): File = File(workDir, ".config/magpie")
    fun providersFile(): File = File(configDir(), "providers.json")
    fun usageFile(): File = File(configDir(), "usage.jsonl")

    /**
     * 轻量包没有 bun：在 [configDir]/plugins.json 落一份「关闭插件宿主」的默认配置，
     * 避免 magpie 每次都尝试下载 bun 再 fork/exec 失败。
     *
     * 硬性约束：
     *  - 仅当文件不存在时创建；用户已有 plugins.json（装过插件 / 面板里改过）绝不覆盖。
     *  - 原子写：先写同目录 .tmp 再 rename，失败静默（try/catch），不影响网关启动。
     */
    private fun ensurePluginsDisabled() {
        try {
            val file = File(configDir(), "plugins.json")
            if (file.exists()) return                     // 用户已有配置：一字不动
            val dir = file.parentFile ?: return
            if (!dir.exists() && !dir.mkdirs()) return    // 目录建不出来就放弃（静默）
            val tmp = File(dir, "plugins.json.tmp")
            tmp.writeText(
                "{\"revision\": 0, \"global\": {\"enabled\": false, \"selected\": []}, \"projects\": {}}",
                Charsets.UTF_8,
            )
            // rename 前再确认一次，尽量缩小 TOCTOU 窗口，避免覆盖刚被创建的用户文件
            if (file.exists() || !tmp.renameTo(file)) {
                tmp.delete()
                return
            }
            LogBus.emit("[app] 轻量包无 bun：已关闭插件宿主，避免反复下载失败")
        } catch (_: Exception) {
            // 静默：写配置失败绝不能影响网关启动
        }
    }

    @Synchronized
    fun start(): Boolean {
        if (isProcessAlive()) return true
        val s = settings.state.value
        val nativeDir = app.applicationInfo.nativeLibraryDir
        // 优先用「网关更新」下载到 filesDir 的新版二进制，其次用 APK 内置的 libmagpie.so
        val staged = GatewayUpdater.binFile(app)
        val useStaged = staged.exists() && staged.length() > 1024 * 1024
        val bin = if (useStaged) staged else File(nativeDir, "libmagpie.so")
        if (!bin.exists()) {
            _status.value = _status.value.copy(running = false, lastError = "缺少网关二进制")
            LogBus.emit("[app] 未找到网关二进制: ${bin.absolutePath}")
            return false
        }
        if (useStaged) LogBus.emit("[app] 使用已下载的网关 ${GatewayUpdater.stagedVersion(app)}")

        // 轻量包（-Pmagpie.dropBun=true）剔除了 libmagpiebun.so：magpie 找不到 MAGPIE_BUN 时
        // 会自行下载 bun 到 .cache/magpie/bun/<ver>/magpie-bun 再 fork/exec，Android 上必然失败，
        // 表现为插件类账号永远「加载中」并反复报 fork/exec。这里在 env 组装之前落一份
        // 「关闭插件宿主」的默认 plugins.json —— 但只在文件不存在时创建，绝不复写用户已有配置。
        val bunRuntime = File(nativeDir, "libmagpiebun.so")
        if (!bunRuntime.exists()) ensurePluginsDisabled()

        val bindHost = if (s.allowLan) "0.0.0.0" else "127.0.0.1"
        val args = listOf(
            "web",
            "--addr", "$bindHost:${s.panelPort}",
            "--gateway",
            "--no-open",
        )

        // 已实测：/data/data/<pkg>/files 下只要文件带 x 位就能直接 exec
        // （ELF 的 PT_INTERP 会让内核自动走 linker64）。
        // 不能用 "linker64 <bin> args"，那会让 magpie 把 bin 路径当成 agent 名。
        if (useStaged) {
            runCatching { bin.setExecutable(true, false) }
        }
        val pb: ProcessBuilder = if (bin.canExecute()) {
            ProcessBuilder(listOf(bin.absolutePath) + args)
        } else {
            ProcessBuilder(listOf("/system/bin/linker64", bin.absolutePath) + args)
        }
        pb.directory(workDir)
        pb.redirectErrorStream(true)
        val env = pb.environment()
        env["HOME"] = workDir.absolutePath
        env["TMPDIR"] = app.cacheDir.absolutePath
        env["TZ"] = TimeZone.getDefault().id
        env["MAGPIE_WEB_KEY"] = s.webKey
        launchedWebKey = s.webKey
        // magpie 只认 caller-keys.json 里由面板创建的密钥；
        // 这里仅在用户显式填过 key 时透传，绝不自行生成。
        if (s.gatewayKey.isNotBlank()) env["MAGPIE_GATEWAY_KEY"] = s.gatewayKey
        env["MAGPIE_ADDR"] = "$bindHost:${s.gatewayPort}"
        // Android 10+ 禁止执行 app 数据目录里的文件（noexec），
        // 而 nativeLibraryDir 是可执行的。magnet 自己下载的 bun 会被系统拒绝，
        // 所以把 bun 作为 libmagpiebun.so 一起打包，并指给 MAGPIE_BUN。
        val bun = File(nativeDir, "libmagpiebun.so")
        if (bun.exists()) {
            env["MAGPIE_BUN"] = bun.absolutePath
            LogBus.emit("[app] 插件运行时 bun = ${bun.absolutePath}")
        }
        env["DISABLE_AUTOUPDATER"] = "1"

        return try {
            val p = pb.start()
            process = p
            startAt = System.currentTimeMillis()
            _status.value = GatewayStatus(
                running = true, pid = pidOf(p),
                panelPort = s.panelPort, gatewayPort = s.gatewayPort, uptimeMs = 0,
            )
            LogBus.emit("[app] 网关已启动 pid=${pidOf(p)} 面板=${bindHost}:${s.panelPort} 网关=${bindHost}:${s.gatewayPort}")
            readerJob?.cancel()
            readerJob = scope.launch { pumpOutput(p) }
            scope.launch { watchExit(p) }
            if (useStaged) {
                // 新二进制若 6 秒内端口没起来，判定不可用并回退到内置版本
                scope.launch {
                    var ok = false
                    for (i in 1..15) {
                        delay(1000)
                        if (!p.isAlive) break                       // 进程已退出，直接判失败
                        if (probePanel(500) || probeGateway(500)) { ok = true; break }
                    }
                    if (!ok) {
                        LogBus.emit("[app] 下载的网关未能启动，回退到内置版本")
                        stop()
                        GatewayUpdater.revert(app)
                        delay(800)
                        start()
                    }
                }
            }
            true
        } catch (e: Exception) {
            _status.value = GatewayStatus(running = false, lastError = e.message)
            LogBus.emit("[app] 启动失败: ${e.message}")
            if (useStaged) {
                // e.g. SELinux 拦 files 下 exec：自动回退内置版本
                LogBus.emit("[app] 回退到 APK 内置网关")
                GatewayUpdater.revert(app)
                process = null
                try {
                    val bin2 = File(nativeDir, "libmagpie.so")
                    val pb2 = ProcessBuilder(listOf(bin2.absolutePath) + args)
                    pb2.directory(workDir); pb2.redirectErrorStream(true)
                    val env2 = pb2.environment()
                    env2["HOME"] = workDir.absolutePath
                    env2["TMPDIR"] = app.cacheDir.absolutePath
                    env2["TZ"] = TimeZone.getDefault().id
                    env2["MAGPIE_WEB_KEY"] = s.webKey
                    launchedWebKey = s.webKey
                    if (s.gatewayKey.isNotBlank()) env2["MAGPIE_GATEWAY_KEY"] = s.gatewayKey
                    env2["MAGPIE_ADDR"] = "$bindHost:${s.gatewayPort}"
                    val bun = File(nativeDir, "libmagpiebun.so")
                    // 与 start() 顶部同口径兜底：轻量包无 bun 时关闭插件宿主（幂等，已有文件不覆盖）
                    if (!bun.exists()) ensurePluginsDisabled()
                    if (bun.exists()) env2["MAGPIE_BUN"] = bun.absolutePath
                    env2["DISABLE_AUTOUPDATER"] = "1"
                    val p2 = pb2.start()
                    process = p2
                    startAt = System.currentTimeMillis()
                    _status.value = GatewayStatus(running = true, pid = pidOf(p2),
                        panelPort = s.panelPort, gatewayPort = s.gatewayPort, uptimeMs = 0)
                    readerJob?.cancel()
                    readerJob = scope.launch { pumpOutput(p2) }
                    scope.launch { watchExit(p2) }
                    LogBus.emit("[app] 已回退启动 pid=${pidOf(p2)}")
                    return true
                } catch (e2: Exception) {
                    LogBus.emit("[app] 回退仍失败: ${e2.message}")
                    return false
                }
            }
            false
        }
    }

    private suspend fun pumpOutput(p: Process) {
        try {
            BufferedReader(InputStreamReader(p.inputStream)).use { br ->
                while (true) {
                    val line = br.readLine() ?: break
                    LogBus.emit(line)
                }
            }
        } catch (_: Exception) {
        }
    }

    private suspend fun watchExit(p: Process) {
        val code = try { p.waitFor() } catch (e: Exception) { -1 }
        if (process === p) {
            _status.value = _status.value.copy(running = false, pid = -1, lastError = "进程退出 code=$code")
            LogBus.emit("[app] 网关进程退出 code=$code")
        }
    }

    @Synchronized
    fun stop() {
        val p = process ?: return
        LogBus.emit("[app] 正在停止网关 (SIGTERM)")
        try {
            p.destroy()
        } catch (e: Exception) {
            LogBus.emit("[app] 发送 SIGTERM 失败（进程可能已退出）: ${e.javaClass.simpleName}: ${e.message}")
        }
        scope.launch {
            delay(8000)
            if (p.isAlive) {
                try {
                    p.destroyForcibly()
                    LogBus.emit("[app] SIGTERM 8 秒未退出，已强制杀死进程")
                } catch (e: Exception) {
                    LogBus.emit("[app] 强制杀进程失败: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }
        process = null
        readerJob?.cancel()
        _status.value = _status.value.copy(running = false, pid = -1)
    }

    /**
     * 重启网关。**会阻塞调用线程**（stop 后要等端口释放 600ms），只允许在 IO 线程调用；
     * 主线程/UI 侧一律用 [restartAsync]。
     */
    @Synchronized
    fun restart(): Boolean { stop(); Thread.sleep(600); return start() }

    /**
     * 非阻塞重启：把「停 + 等端口释放 + 起」整段丢到 IO 线程。
     *
     * 之前 PanelScreen 在组合体/AndroidView factory（主线程）里直接调 [restart]，
     * key 变更时就是主线程活睡 600ms，轻则掉帧重则 ANR。
     */
    fun restartAsync() {
        if (restarting.compareAndSet(false, true)) {
            scope.launch {
                try { runCatching { restart() } } finally { restarting.set(false) }
            }
        }
    }

    /** 是否有一次异步重启在路上（避免连点「重启」堆一串）。 */
    private val restarting = java.util.concurrent.atomic.AtomicBoolean(false)

    fun isProcessAlive(): Boolean = process?.isAlive == true

    /** 进程活着但用的还是旧面板 key（例如刚重置过），需要重启才能让新 key 生效。 */
    fun webKeyChanged(): Boolean =
        isProcessAlive() && launchedWebKey != settings.state.value.webKey

    /** 若 key 已变更则自动重启，返回是否发生了重启。 */
    fun ensureWebKeyApplied(): Boolean {
        if (!webKeyChanged()) return false
        LogBus.emit("[app] 面板 key 已变更，重启网关使其生效")
        // 不在调用线程上等：本方法会在主线程（面板组合体 / factory）被调用，
        // 只要「确实变了」这件事同步告诉调用方即可，重启本身丢后台。
        restartAsync()
        return true
    }

    /** 探测面板端口是否已接受连接（真·健康检查）。 */
    fun probePanel(timeoutMs: Int = 1200): Boolean {
        val port = settings.state.value.panelPort
        return try {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), timeoutMs) }
            true
        } catch (_: Exception) { false }
    }

    /**
     * 端口有人监听，但监听者是否认我们保存的面板 key？
     *
     * 背景：magpie 自己不持久化 web key —— 不给 MAGPIE_WEB_KEY 时每次启动都生成新 key。
     * 若 3430 被「外部/第二份没带 env 的 magpie」占着（如 Termux:Boot 自启、残留进程），
     * 端口探测会误判为健康，而那台 magpie 每开机换新 key，用户手里的旧 URL 全部 401。
     *
     * 判定：GET /?k=<当前 webKey>，不跟随重定向。带正确 key 时服务端回 303（登录并下发 cookie），
     * 外部实例/钥匙不对会回 401。返回 true = 监听者认我们的 key（健康）；
     * false = 端口通但 key 不被认可（可疑外来实例），调用方据此告警而不是盲目信任。
     *
     * 只读探测，不改变任何会话/配置；任何异常按「不认可」处理（保守）。
     */
    fun panelAcceptsOurKey(timeoutMs: Int = 1200): Boolean {
        val s = settings.state.value
        if (s.webKey.isBlank()) return false
        val conn = try {
            (URL("http://127.0.0.1:${s.panelPort}/?k=${s.webKey}").openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                requestMethod = "GET"
            }
        } catch (_: Exception) { return false }
        return try {
            val code = conn.responseCode
            // 303/302 = 带 key 登录成功；200 也可能是已登录页；401 = key 不被认可
            code != HttpURLConnection.HTTP_UNAUTHORIZED
        } catch (_: Exception) {
            false
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 端口在线但认不出我们的 key —— 基本可断定是外部实例占用。
     * 只在「我们自己的子进程不在」时才有意义（自己占端口时 [panelAcceptsOurKey] 必为 true）。
     */
    fun isForeignPanelOnPort(timeoutMs: Int = 1200): Boolean =
        !isProcessAlive() && probePanel(timeoutMs) && !panelAcceptsOurKey(timeoutMs)

    fun probeGateway(timeoutMs: Int = 1200): Boolean {
        val port = settings.state.value.gatewayPort
        return try {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), timeoutMs) }
            true
        } catch (_: Exception) { false }
    }

    fun refreshUptime() {
        if (isProcessAlive() && startAt > 0) {
            _status.value = _status.value.copy(uptimeMs = System.currentTimeMillis() - startAt)
        }
    }

    fun installInfo(): String {
        val dir = app.applicationInfo.nativeLibraryDir
        return "ABI=${Build.SUPPORTED_ABIS.firstOrNull() ?: "?"} nativeLib=$dir sdk=${Build.VERSION.SDK_INT}"
    }


    /** Process.pid() 是 API26+，minSdk24 用反射兜底。 */
    private fun pidOf(p: Process): Long = try {
        val m = Process::class.java.getMethod("pid")
        (m.invoke(p) as Long)
    } catch (_: Exception) { -1L }

    companion object {
        @Volatile private var INSTANCE: GatewayManager? = null
        fun get(context: Context): GatewayManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: GatewayManager(context.applicationContext).also { INSTANCE = it }
            }
    }
}
