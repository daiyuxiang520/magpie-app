package com.usemagpie.app.core

import android.content.Context
import com.usemagpie.app.BuildConfig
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

    /** 网关 stdout 里打印的面板链接 `?k=<key>`（用于自动对齐实际 key）。 */
    private val webKeyInLine = Regex("[?&]k=([A-Za-z0-9._~-]{16,})")

    /**
     * 托管进程「异常退出」回调：只有退出的是当前托管的那个进程时才回调（主动 stop/restart
     * 会先把 [process] 置空，不会触发）。在 IO 线程调用，实现方需自行切线程。
     * 用途：让前台服务的看门狗不必干等下一个 30s tick，进程一死就能在 ~1s 内开始恢复。
     */
    @Volatile var onProcessExit: ((exitCode: Int) -> Unit)? = null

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
        // 用户主动停止过：任何「迟到的」启动（看门狗 restartAsync 的 600ms 等待窗口、
        // 后台线程兜底）都不许把网关重新拉起来，避免留下没有前台通知的孤儿进程。
        // 正规的「用户手动启动」会先在 GatewayService.onStartCommand 里清掉这个标记，
        // 所以不会被误拦。
        if (KeepAlive.isUserStopped(app)) {
            LogBus.emit("[app] 用户已主动停止网关，取消本次启动")
            _status.value = _status.value.copy(running = false, pid = -1, lastError = "用户已停止网关")
            return false
        }
        if (isProcessAlive()) return true
        val s = settings.state.value
        val nativeDir = app.applicationInfo.nativeLibraryDir
        // 优先用「网关更新」下载到 filesDir 的新版二进制，其次用 APK 内置的 libmagpie.so
        val staged = GatewayUpdater.binFile(app)
        // targetSdk>=29 的应用私有目录是 noexec：下载来的二进制根本 exec 不了（error=13）。
        // 先探测一次，不能执行就立刻回退，绝不为它去杀正在运行的网关（那正是「重连」的来源）。
        val stagedExists = staged.exists() && staged.length() > 1024 * 1024
        val stagedUsable = stagedExists && canExec(staged)
        if (stagedExists && !stagedUsable) {
            LogBus.emit("[app] 下载的网关无法执行（私有目录 noexec），已回退内置版本；升级请安装新 APK")
            runCatching { GatewayUpdater.revert(app) }
        }
        val useStaged = stagedUsable
        // 只有「没有待生效的新二进制」时才接管残留网关（本进程无句柄、但端口上认本机 key）。
        // 有待升级的新二进制时必须让新版本真正跑起来，否则升级永远不生效。
        // 端口在听、且不是明确 401 就优先接管（探测超时=UNKNOWN 也接管）：
        // 否则「健康孤儿网关恰好探测超时」会再 spawn 一个 → 抢端口失败、本次启动失败（短暂断流）。
        if (probePanel(300) && panelKeyStatus(300) != KeyProbe.REJECTED) {
            val runningVer = gatewayVersion()
            // 版本读不到（超时/鉴权失败）也先接管，别误当旧版把它杀掉。
            if (runningVer == null || runningVer == BuildConfig.GATEWAY_VERSION) {
                // 同版本：即使有待下载的二进制也直接接管，避免「先杀再建」造成每次重开都断流。
                launchedWebKey = s.webKey
                _status.value = GatewayStatus(
                    running = true, pid = -1,
                    panelPort = s.panelPort, gatewayPort = s.gatewayPort, uptimeMs = 0,
                )
                LogBus.emit("[app] 接管现存网关（版本 $runningVer）")
                return true
            }
            // 端口上是旧版本：清理后强制启用本次内置版本
            LogBus.emit("[app] 现存网关是旧版本 ${runningVer ?: "?"}，清理后启用内置 ${BuildConfig.GATEWAY_VERSION}")
            killOrphanGateways()
            runCatching { Thread.sleep(600) }
        }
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
                    // 解析本次网关启动横幅里的面板链接（“magpie web on http://…?k=<key>”）。
                    // 只认启动横幅、且必须是「当前托管的这个子进程」的输出：绝不从普通请求日志、
                    // 旧进程或外来实例的输出里采纳 key（安全）。
                    // 这样即使 magpie 不认 MAGPIE_WEB_KEY、每次 run 换新 key，App 也会
                    // 自动对齐到真实 key，用户不必再手动输入/粘贴新的面板 URL。
                    val isBanner = line.contains("magpie web on") ||
                        (line.contains("magpie web") && line.contains("http"))
                    if (process === p && p.isAlive && isBanner && line.contains("?k=")) {
                        webKeyInLine.find(line)?.groupValues?.getOrNull(1)?.let { k ->
                            val cur = settings.state.value.webKey
                            if (k != cur && settings.adoptWebKey(k)) {
                                launchedWebKey = k
                                LogBus.emit("[app] 已采用本网关启动横幅里的面板 key（…${k.takeLast(4)}），面板 URL 已自动对齐")
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) { }
    }

    private suspend fun watchExit(p: Process) {
        val code = try { p.waitFor() } catch (e: Exception) { -1 }
        if (process === p) {
            val upSec = if (startAt > 0) ((System.currentTimeMillis() - startAt) / 1000).coerceAtLeast(0) else 0
            // 把退出原因翻译成人话，便于用户/远程排查「后台挂久了就停」到底是被谁杀的。
            val why = when (code) {
                0 -> "正常退出"
                137, 9 -> "被系统杀死（SIGKILL，常见于内存回收/后台冻结）"
                143, 15 -> "收到 SIGTERM"
                else -> "异常退出 code=$code"
            }
            _status.value = _status.value.copy(running = false, pid = -1, lastError = "$why（运行 ${upSec}s）")
            LogBus.emit("[app] 网关进程退出：$why（code=$code，运行 ${upSec}s），交由看门狗恢复")
            // 通知前台服务立刻安排恢复（服务已销毁/用户主动停止时实现方会自行忽略）。
            runCatching { onProcessExit?.invoke(code) }
        }
    }

    @Synchronized
    fun stop() {
        // 先按 pid 结束真正的网关进程（升级/停止时确保端口释放，否则新二进制绑定失败）。
        killGatewayPids()
        val p = process ?: run {
            _status.value = _status.value.copy(running = false, pid = -1)
            return
        }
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
        // 【稳定性修复】若网关其实已经在接受当前 key（例如刚采纳了它打印的 key），就不重启——
        // 避免 key 微小差异/采纳竞态导致的周期性重启（表现为「时不时断开」）。
        if (panelKeyStatus(800) != KeyProbe.REJECTED) {
            launchedWebKey = settings.state.value.webKey
            return false
        }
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
     * 判定：GET /?k=<当前 webKey>，不跟随重定向。带正确 key 时服务端回 303（登录并下发 cookie）
     * 或 2xx/3xx → ACCEPTED；明确 401 → REJECTED（外部实例/钥匙不对）；超时、连接异常、
     * 5xx 等一律 UNKNOWN（不能据此判定不认可，更不能据此重启健康网关）。
     *
     * 只读探测，不改变任何会话/配置；任何异常都按 UNKNOWN 处理（保守）。
     */
    enum class KeyProbe { ACCEPTED, REJECTED, UNKNOWN }

    /**
     * 三态探测：只有**明确 401** 才是「key 不被认可」。
     * 超时/连接异常/5xx 一律 UNKNOWN —— 面板是 1.3MB SPA，忙起来 700ms 探测经常超时，
     * 把超时当 rejected 会误判并重启本来健康的网关（= 用户看到的「时不时断开」）。
     */
    fun panelKeyStatus(timeoutMs: Int = 1200): KeyProbe {
        val s = settings.state.value
        if (s.webKey.isBlank()) return KeyProbe.UNKNOWN
        val conn = try {
            (URL("http://127.0.0.1:${s.panelPort}/?k=${s.webKey}").openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                requestMethod = "GET"
            }
        } catch (_: Exception) { return KeyProbe.UNKNOWN }
        return try {
            when (conn.responseCode) {
                HttpURLConnection.HTTP_UNAUTHORIZED -> KeyProbe.REJECTED
                in 200..399 -> KeyProbe.ACCEPTED
                else -> KeyProbe.UNKNOWN
            }
        } catch (_: Exception) {
            KeyProbe.UNKNOWN
        } finally {
            conn.disconnect()
        }
    }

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
        // Android 的 java.lang.Process 不一定有 pid()：先试方法，再退回读实现类（libcore ProcessImpl）的 pid 字段。
        runCatching { (Process::class.java.getMethod("pid").invoke(p) as Long) }.getOrNull()
            ?: runCatching {
                val f = p.javaClass.getDeclaredField("pid")
                f.isAccessible = true
                (f.get(p) as Int).toLong()
            }.getOrNull()
            ?: -1L
    } catch (_: Exception) { -1L }

    /** 网关输出文件（脱离 App 后仍能写；App 重开时再跟文件）。 */
    fun gatewayLogFile(): File = File(workDir, "gateway.log")

    /** 扫描 /proc，找出所有「本 App 路径的 libmagpie」进程 pid（含脱离 App 的网关）。 */
    fun gatewayPids(): List<Int> = try {
        val nd = File(app.applicationInfo.nativeLibraryDir, "libmagpie.so").absolutePath
        val myPid = android.os.Process.myPid()
        File("/proc").listFiles()?.mapNotNull { d ->
            val pid = d.name.toIntOrNull() ?: return@mapNotNull null
            if (pid == myPid) return@mapNotNull null
            val cmd = runCatching { File(d, "cmdline").readBytes().toString(Charsets.UTF_8).trim('\u0000', ' ') }.getOrNull() ?: return@mapNotNull null
            if (cmd.contains("libmagpie.so") && (cmd.contains(nd) || cmd.contains(app.filesDir.absolutePath))) pid else null
        }.orEmpty()
    } catch (_: Exception) { emptyList() }

    private fun killGatewayPids() {
        gatewayPids().forEach { pid ->
            runCatching { android.os.Process.killProcess(pid) }
            LogBus.emit("[app] 已结束网关进程 pid=$pid")
        }
    }

    /** 读取正在监听的网关注入的版本（GET /，magpie 会返回 {"version":"…"}）。失败返回 null。 */
    fun gatewayVersion(timeoutMs: Int = 1200): String? = try {
        java.net.URL("http://127.0.0.1:${settings.state.value.gatewayPort}/").openConnection()
            .let { it as java.net.HttpURLConnection }.apply {
                requestMethod = "GET"; connectTimeout = timeoutMs; readTimeout = timeoutMs
            }.let { c ->
                try {
                    if (c.responseCode in 200..299) {
                        val body = c.inputStream.bufferedReader().use { it.readText() }
                        Regex("\"version\"[ ]*:[ ]*\"([^\"]+)\"").find(body)?.groupValues?.getOrNull(1)
                    } else null
                } finally { c.disconnect() }
            }
    } catch (_: Exception) { null }

    /** 探测某个文件能否被 exec（私有目录在 targetSdk>=29 是 noexec，会直接 EACCES）。 */
    private fun canExec(f: File): Boolean = try {
        f.setExecutable(true, false)
        val p = ProcessBuilder(f.absolutePath, "--version").redirectErrorStream(true).start()
        p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)
        runCatching { p.destroy() }
        true
    } catch (_: Exception) { false }

    /**
     * 杀掉「本 App 拉起、但现在不属于当前进程句柄」的孤儿网关（按 /proc cmdline 里的本包路径识别）。
     * 用途：升级换二进制前清端口；只动我们自己的路径，绝不碰外部 magpie。
     */
    fun killOrphanGateways() {
        try {
            val nd = File(app.applicationInfo.nativeLibraryDir, "libmagpie.so").absolutePath
            val myPid = android.os.Process.myPid()
            File("/proc").listFiles()?.forEach { d ->
                val pid = d.name.toIntOrNull() ?: return@forEach
                if (pid == myPid) return@forEach
                val cmd = runCatching { File(d, "cmdline").readBytes().toString(Charsets.UTF_8).trim('\u0000', ' ') }.getOrNull() ?: return@forEach
                if (cmd.contains("libmagpie.so") && (cmd.contains(nd) || cmd.contains(app.filesDir.absolutePath))) {
                    runCatching { android.os.Process.killProcess(pid) }
                    LogBus.emit("[app] 已清理残留网关进程 pid=$pid（升级前换二进制）")
                }
            }
        } catch (_: Exception) { }
    }

    companion object {
        @Volatile private var INSTANCE: GatewayManager? = null
        fun get(context: Context): GatewayManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: GatewayManager(context.applicationContext).also { INSTANCE = it }
            }
    }
}
