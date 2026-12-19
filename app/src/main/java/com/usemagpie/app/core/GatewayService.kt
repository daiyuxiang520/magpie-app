package com.usemagpie.app.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings as SysSettings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.usemagpie.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 前台服务：持有 magpie 网关进程，保证在后台长期存活。
 *
 * 三层职责：
 *  1) 进程守护：看门狗每 [WATCHDOG_MS]（30 秒）检查一次子进程，死了按指数退避重启
 *     （30s→60s→120s 封顶），连续稳定运行 [STABLE_MS]（2 分钟）后重置失败计数；
 *  2) 状态通知：通知栏常驻显示「网关状态 + 今日请求/Token + 最近一次请求」，
 *     折叠态两行，展开态（BigTextStyle）带面板/网关地址、运行时长、模型 TOP3；
 *  3) 一键操作：面板 / 停止 / 重启 / 日志 四个 action，全部走 PendingIntent + FLAG_IMMUTABLE，
 *     不做 broadcast 中转（Android 12 起禁止通知 trampoline）。
 *     「面板」「日志」都是 Activity PendingIntent，带 `page` extra 让 MainActivity 直接落到对应页。
 *
 * 通知刷新策略（避免频繁 notify 唤醒系统）：
 *  - 看门狗 30s 一轮，每轮在 IO 线程探测端口 + 增量读 usage.jsonl；
 *  - 两次 notify 至少间隔 [NOTIFY_GAP_MS]（15 秒），所以实际节奏由 30s 轮询决定；
 *  - 只有「文案签名」变化才 notify；同一签名不重复推；
 *  - 两次 notify 至少间隔 [NOTIFY_GAP_MS]（15 秒），差额由延迟 Runnable 补齐，不会丢更新。
 *
 * 服务被杀时靠 START_STICKY + 闹钟 + JobScheduler 三层兜底。
 */
class GatewayService : Service() {

    /** 通知里显示的四种状态。 */
    private enum class Phase { STARTING, RUNNING, STOPPED, ERROR }

    /** 通知文案四要素，也用来做「内容是否变化」的签名。 */
    private data class NotifContent(
        val title: String,
        val text: String,
        val sub: String,
        val big: String,
    )

    private lateinit var gm: GatewayManager
    private lateinit var stats: RequestStats
    private lateinit var limitWatcher: LimitWatcher
    private val handler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshing = AtomicBoolean(false)
    /** 是否正有一次「fork 网关进程」在路上：start() 是同步重活，统一丢 IO 线程并去重。 */
    private val starting = AtomicBoolean(false)

    private var userStopped = false

    /** 1x1 透明悬浮窗：常驻使进程保持 perceptible，避免后台被冻结（v1.0.0 曾删除，已恢复）。 */
    private var overlay: View? = null
    /** 服务已销毁：销毁后任何延迟回调都不能再拉起网关（否则会留下无前台通知的孤儿进程）。 */
    @Volatile private var destroyed = false
    private var wake: PowerManager.WakeLock? = null

    // ---- 通知状态（都在主线程写）----
    @Volatile private var phase = Phase.STARTING
    @Volatile private var phaseReason: String? = null
    @Volatile private var statsSnap: RequestStats.Snapshot? = null
    private var uptimeMs = 0L
    private var startedAtMs = 0L
    private var lastSig = ""
    private var lastNotifyAt = 0L
    private var pendingNote: Notification? = null
    private var pendingSig = ""
    private var flushScheduled = false
    private var notifBlockedLogged = false
    private var lastWakeRenewAt = 0L
    /** 上次「外来 magpie 占端口」告警时刻（elapsedRealtime），10 分钟去抖防刷屏。 */
    private var lastForeignWarnAt = 0L

    /**
     * 最近一次「面板端口探测成功」的时刻（elapsedRealtime）。
     * 用来兜住「进程还活着、但已经卡死不响应」这种看门狗原本抓不到的情况：
     * 只看 isProcessAlive() 会把「活着但停止服务」误判为健康，永远不重启——
     * 正好对应「后台挂久了就停止响应」。见 watchdog 里的卡死判定。
     */
    private var lastPortOkAt = 0L
    /** 上次因「长时间无响应」触发重启的时刻，做 10 分钟去抖，避免重启风暴。 */
    private var lastUnresponsiveRestartAt = 0L

    // ---- 自愈退避状态（都在主线程读写）----
    /** 连续启动失败次数；0 = 当前无连续失败。 */
    private var consecutiveFailures = 0
    /** 最近一次发现进程退出 / 启动失败的时刻（elapsedRealtime），用于计算退避窗口。 */
    private var lastDeadAt = 0L

    // ---- 启动后 webKey 校验/一次性自愈（修「每次重启都要重新输入面板 URL」）----
    /** 本轮启动是否已确认「面板认当前 key」。 */
    @Volatile private var keyCheckDone = false
    /** 本轮启动已尝试重启让 MAGPIE_WEB_KEY 生效的次数。 */
    private var keyHealAttempts = 0
    /** 上次触发 key 自愈重启的时刻（wall clock），做间隔去抖。 */
    private var lastKeyHealAt = 0L
    /** 已放弃自愈时只提示一次，避免刷屏。 */
    private var keyHealGaveUp = false

    private fun resetKeyVerification() {
        keyCheckDone = false
        keyHealAttempts = 0
        lastKeyHealAt = 0L
        keyHealGaveUp = false
    }

    /**
     * 退避时长（第 2 次及以后的连续失败）：
     * 第 1 次失败后 30s，第 2 次 60s，第 3 次及以后 120s 封顶。
     *
     * 注意：**首次发现进程退出不做退避，立即尝试恢复**（见 watchdog）。原来首次要白等 30s，
     * 是「进程死了半天不回来」的一个直接原因。
     */
    private fun backoffMs(failures: Int): Long = when {
        failures <= 1 -> WATCHDOG_MS              // 第一次失败后：30s
        failures == 2 -> 60_000L                  // 60s
        else -> MAX_BACKOFF_MS                    // 120s 封顶
    }

    /**
     * 看门狗周期：省电档 30s；响应优先档 15s（用户更需要「死了马上回来」）。
     * 读的是内存 StateFlow，开销可忽略。
     */
    private fun watchdogIntervalMs(): Long =
        if (Settings.get(this).state.value.batterySaver) WATCHDOG_MS else WATCHDOG_RESPONSIVE_MS

    private val flushRunnable = Runnable {
        flushScheduled = false
        doFlush()
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (userStopped || destroyed) return
            // 常驻透明悬浮窗：让进程被系统判为「可见」，不会被后台冻结。
            // （v1.0.0 曾删掉它 → 切到其他 App 几分钟后网关断联，用户复现；故恢复常驻。）
            installOverlay()
            // 周期自愈：ColorOS 会时不时把 cached_apps_freezer 改回 device_default；
            // 已授权 WRITE_SECURE_SETTINGS 时自动关掉，否则静默跳过。
            KeepAlive.autoFreezerOff(this@GatewayService)
            val now = SystemClock.elapsedRealtime()
            val alive = gm.isProcessAlive()

            if (alive) {
                // 进程活着：稳定跑满 STABLE_MS 就把之前的连续失败计数清零。
                if (lastDeadAt > 0L && now - lastDeadAt >= STABLE_MS) {
                    if (consecutiveFailures > 0) {
                        LogBus.emit("[app] 自愈重置：连续稳定运行 ${STABLE_MS / 1000}s，清除失败计数（原 $consecutiveFailures 次）")
                    }
                    consecutiveFailures = 0
                    lastDeadAt = 0L
                    phaseReason = null
                }
                if (gm.webKeyChanged()) {
                    // 面板 key 被重置过：进程还活着但认的是旧 key，重启使新 key 生效
                    gm.ensureWebKeyApplied()
                } else {
                    gm.refreshUptime()
                }
                // 【稳定性修复】不再因「探测不到」自动重启网关。
                // 后台/息屏时 doRefresh 可能停更，lastPortOkAt 变旧 → 健康的网关被误判卡死 →
                // 周期性重启 = 用户感知的「时不时断开」（最早版本没有该机制）。只在进程真死时才重启（见 else）。
                // 这里仅低频留痕便于诊断，绝不动作。
                val nowU = SystemClock.elapsedRealtime()
                if (lastPortOkAt == 0L) lastPortOkAt = nowU
                val ranFor = if (startedAtMs > 0L) System.currentTimeMillis() - startedAtMs else Long.MAX_VALUE
                if (nowU - lastPortOkAt > UNRESPONSIVE_MS &&
                    ranFor > UNRESPONSIVE_MS &&
                    nowU - lastUnresponsiveRestartAt > UNRESPONSIVE_RESTART_GAP
                ) {
                    LogBus.emit("[app] 提示：面板已 ${(nowU - lastPortOkAt) / 1000}s 未探活（不再自动重启，避免误杀健康网关）")
                    lastUnresponsiveRestartAt = nowU
                    lastPortOkAt = nowU
                }
                handler.postDelayed(this, watchdogIntervalMs())
                requestRefresh()
                return
            }

            // 进程死了：首次发现立即尝试恢复；之后按退避窗口节流，避免崩溃循环风暴。
            val firstDetection = lastDeadAt == 0L
            if (firstDetection) lastDeadAt = now
            val delay = if (firstDetection) 0L else backoffMs(consecutiveFailures)
            val waited = now - lastDeadAt
            if (waited < delay) {
                // 还没等到退避窗口：本轮不动，只更新状态与日志。
                val reason = gm.status.value.lastError ?: "网关进程已退出"
                val left = (delay - waited) / 1000
                LogBus.emit("[app] 看门狗：进程已退出（连续失败 $consecutiveFailures 次，$reason），退避中还需 ${left}s")
                phase = Phase.ERROR
                phaseReason = "$reason · ${left}s 后重试"
            } else {
                // 窗口到：尝试重启，成功与否都把失败次数 +1 并记录原因到 LogBus。
                val reason = gm.status.value.lastError ?: "网关进程已退出"
                consecutiveFailures++
                lastDeadAt = now // 重启失败后从本轮重新起算退避窗口
                // 真正的 start() 会 fork ~100MB 的 native 进程，是同步重活：放 IO 线程，
                // 别卡主线程（卡主线程易被判 ANR、也更可能被 ROM 直接杀）。
                if (starting.compareAndSet(false, true)) {
                    phase = Phase.STARTING
                    phaseReason = null
                    ioScope.launch {
                        val ok = runCatching { gm.start() }.getOrDefault(false)
                        handler.post {
                            starting.set(false)
                            // 启动期间用户按了停止 / 服务已销毁：立刻收掉刚 fork 出来的进程，
                            // 否则会留下一个没有前台通知、也没人管理的「孤儿网关」。
                            if (userStopped || destroyed) {
                                LogBus.emit("[app] 启动完成时服务已停止，回收本次拉起的网关进程")
                                runCatching { gm.stop() }
                            } else if (ok) {
                                startedAtMs = System.currentTimeMillis()
                                lastPortOkAt = SystemClock.elapsedRealtime()
                                resetKeyVerification()
                                LogBus.emit("[app] 看门狗：网关已重启（第 $consecutiveFailures 次自愈，原因：$reason）")
                                phase = Phase.STARTING
                                phaseReason = null
                            } else {
                                val err = gm.status.value.lastError ?: reason
                                LogBus.emit("[app] 看门狗：重启失败（第 $consecutiveFailures 次，原因：$err）")
                                phase = Phase.ERROR
                                phaseReason = err
                            }
                            requestRefresh()
                        }
                    }
                }
            }
            requestRefresh()
            handler.postDelayed(this, watchdogIntervalMs())
        }
    }

    /**
     * 进程异常退出回调（GatewayManager 在 IO 线程调用）：把下一次看门狗 tick 提前到 ~1s 后，
     * 这样「进程刚死」不用干等一个完整周期。userStopped 时忽略（用户主动停止后不自启）。
     * 主动 stop/restart 不会触发此回调（GatewayManager 已先置空 process）。
     */
    private val onGatewayExit: (Int) -> Unit = { code ->
        handler.post {
            if (!userStopped && !destroyed) {
                LogBus.emit("[app] 收到进程退出事件（code=$code），提前触发看门狗恢复")
                handler.removeCallbacks(watchdog)
                handler.postDelayed(watchdog, FAST_REVIVE_DELAY_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        gm = GatewayManager.get(this)
        stats = RequestStats(this)
        limitWatcher = LimitWatcher.get(this)
        // 进程一死就提前触发看门狗（~1s 内恢复，而不是等下一个 30s tick）
        gm.onProcessExit = onGatewayExit
        createChannel()
        handler.postDelayed(watchdog, watchdogIntervalMs())
        ensureForegroundEarly()
    }

    // 服务一创建就进前台（含 START_STICKY 重建时没有 intent 的情况），
    // 与主流常驻服务一致：始终是 FGS + 常驻通知，不靠悬浮窗。
    // （放在 onStartCommand 之前，避免重建时出现“非前台”窗口被系统限制。）
    private fun ensureForegroundEarly() { runCatching { promoteForeground() } }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        // 每次「启动/重启」都重置 key 校验状态（新的进程需要重新确认一次）。
        resetKeyVerification()

        // 进前台通知前先摆到「启动中」，避免上一轮残留的「异常」文案先闪一下
        if (action != ACTION_STOP) {
            phase = Phase.STARTING
            phaseReason = null
        }
        // 注意：**停止流程也必须先 promoteForeground 一下**。磁贴的降级路径会用
        // startForegroundService(ACTION_STOP) 下发（见 GatewayTileService），此时系统要求
        // 5 秒内必须调用过 startForeground，否则直接抛「did not then call Service.startForeground()」
        // 并 ANR/崩溃。promote 后马上 stopForeground 即可，成本可忽略。
        promoteForeground()

        when (action) {
            ACTION_STOP -> {
                userStopped = true
                // 跨进程记住「用户主动停止」：开机广播/Job/切换省电档都不再自动拉起，
                // 直到用户下次主动启动（正常启动路径会清掉这个标记）。
                KeepAlive.setUserStopped(this, true)
                LogBus.emit("[app] 用户主动停止网关：已取消闹钟/Job，开机与解锁也不再自启")
                phase = Phase.STOPPED
                handler.removeCallbacks(watchdog)
                handler.removeCallbacks(flushRunnable)
                flushScheduled = false
                pendingNote = null
                removeOverlay()
                releaseWake()
                gm.stop()
                AlarmScheduler.cancel(this)
                KeepAlive.cancelJob(this)
                stopForegroundCompat()
                cancelNotifications()
                GatewayTileService.requestRefresh(this)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                userStopped = false
                KeepAlive.setUserStopped(this, false)
                startedAtMs = 0L
                // 用户主动重启：视为一次人工干预，清空自愈退避状态
                consecutiveFailures = 0
                lastDeadAt = 0L
                phaseReason = null
                phase = Phase.STARTING
                // restart() 里 stop 后要 Thread.sleep(600) 等端口释放，同步调用会卡主线程：
                // 统一走 restartAsync（内部丢 IO 线程）。
                gm.restartAsync()
                startedAtMs = System.currentTimeMillis()
                lastPortOkAt = SystemClock.elapsedRealtime()
                handler.removeCallbacks(watchdog)
                handler.postDelayed(watchdog, watchdogIntervalMs())
                requestRefresh()
                return START_STICKY
            }
        }

        userStopped = false
        // 走到这里说明是「有人主动要网关运行」（用户点启动/打开 App/兜底拉起）：清掉停止标记。
        KeepAlive.setUserStopped(this, false)
        installOverlay()
        syncWake(active = true)
        // gm.start() 会 fork ~100MB native 进程，同步跑在 onStartCommand（主线程）上会拖慢冷启动、
        // 极端情况触发 ANR。丢 IO 线程，用 starting 去重。
        if (starting.compareAndSet(false, true)) {
            phase = Phase.STARTING
            phaseReason = null
            ioScope.launch {
                val ok = runCatching { gm.start() }.getOrDefault(false)
                handler.post {
                    starting.set(false)
                    // 同上：启动过程中被停止/销毁就不留孤儿进程。
                    if (userStopped || destroyed) {
                        LogBus.emit("[app] 启动完成时服务已停止，回收本次拉起的网关进程")
                        runCatching { gm.stop() }
                    } else if (ok) {
                        startedAtMs = System.currentTimeMillis()
                        lastPortOkAt = SystemClock.elapsedRealtime()
                        resetKeyVerification()
                        if (phase != Phase.RUNNING) { phase = Phase.STARTING; phaseReason = null }
                    } else {
                        phase = Phase.ERROR
                        phaseReason = gm.status.value.lastError ?: "网关启动失败"
                    }
                    requestRefresh()
                }
            }
        }
        AlarmScheduler.schedule(this)
        KeepAlive.scheduleJob(this)
        return START_STICKY
    }

    /** 从最近任务划掉时：安排 1.5 秒后补拉。 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!userStopped) {
            LogBus.emit("[app] 任务被移除，安排快速补拉")
            AlarmScheduler.scheduleQuick(this, 1500)
        }
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(flushRunnable)
        flushScheduled = false
        pendingNote = null
        ioScope.cancel()
        // 服务销毁后不再持有回调，避免单例 GatewayManager 反向持有已死的 Service 实例
        if (gm.onProcessExit === onGatewayExit) gm.onProcessExit = null
        removeOverlay()
        releaseWake()
        if (!userStopped) {
            // 被系统回收：不主动 stop 子进程前先记录，交给外部兜底重启
            LogBus.emit("[app] 前台服务被销毁，等待兜底重启")
            AlarmScheduler.scheduleQuick(this, 2000)
        } else {
            gm.stop()
        }
        cancelNotifications()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------------
    // 状态采样：探测端口 + 增量读 usage，全部在 IO 线程
    // ------------------------------------------------------------------

    private fun requestRefresh() {
        // 徽标状态跟着 phase 走（运行中/启动中/异常），与通知文案保持一致。
        (overlay as? OverlayBadge)?.setState(currentBadgeState())
        if (userStopped) return
        if (!refreshing.compareAndSet(false, true)) return // 上一轮还没回，跳过本轮
        ioScope.launch {
            try {
                val st = gm.status.value
                val panel = if (st.running) gm.probePanel(PROBE_MS) else false
                val gw = if (st.running && !panel) gm.probeGateway(PROBE_MS) else false
                // 启动后 key 校验：探活都在 IO 线程做，主线程只做「是否需要重启」的决策。
                // 只在「进程活着且端口已监听」时才多打一次 ?k= 检查，且一旦确认就永久跳过。
                var keyProbe: GatewayManager.KeyProbe? = null
                if (st.running && panel && !keyCheckDone) {
                    keyProbe = gm.panelKeyStatus(PROBE_MS)
                }
                val snap = runCatching { stats.read() }.getOrNull()
                // 限额提醒：复用同一份今日快照，IO 线程同步检查（默认阈值 0 时是空操作）
                runCatching { limitWatcher.check(snap) }
                // 额度预警：自带 10 分钟节流 + 只读缓存（asked=false），不额外加压；失败静默
                runCatching { QuotaWatcher.get(this@GatewayService).check() }
                // 外来实例检测：端口有人监听、但不是我们的子进程、且不认本机面板 key
                // （典型：Termux:Boot 等自启的 magpie 每次开机生成新 key）→ 10 分钟告警一次。
                // 只记日志不重启：抢不到端口，重启也无用；关键是让用户知道根因。
                if (!gm.isProcessAlive() && gm.probePanel(PROBE_MS) && gm.panelKeyStatus(PROBE_MS) == GatewayManager.KeyProbe.REJECTED) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastForeignWarnAt > FOREIGN_WARN_GAP_MS) {
                        lastForeignWarnAt = now
                        LogBus.emit("[app] 面板端口被外部 magpie 占用且不认本机 key：旧 URL 每次开机会失效。关闭 Termux:Boot 等自启 magpie，或在设置里重置面板 key")
                    }
                }
                handler.post { applyState(st, panel || gw, snap) }
                keyProbe?.let { p -> handler.post { onKeyProbeResult(p) } }
            } catch (e: Exception) {
                // 采样失败不能静默：通知栏会一直停在旧数据，没有这条日志就无从判断。
                LogBus.emit("[app] 状态采样失败: ${e.javaClass.simpleName}: ${e.message}")
                refreshing.set(false)
            }
        }
    }

    /**
     * 启动后一次性 key 校验（主线程决策，探测结果由 IO 线程传入）。
     *
     * 场景：进程活着、面板端口也在听，但 GET /?k=<Settings.webKey> 回 401 —— 说明
     * MAGPIE_WEB_KEY 没生效，或网关自己每轮换了 key。处理：
     *  - 若是我们自己子进程：重启一次让 env 生效；若网关根本不读 env，pumpOutput 会把
     *    它打印的真实 key 采纳回来（Settings.adoptWebKey），App 展示的 URL 自动对齐；
     *  - 每次启动最多 [KEY_HEAL_MAX] 次、间隔 [KEY_HEAL_GAP_MS]，且与 ensureWebKeyApplied
     *    互斥（webKeyChanged 时交给它处理），绝不形成重启风暴；
     *  - 只在 isProcessAlive() 成立时动作，外来实例（无我们进程）一律不碰、不改 key。
     */
    private fun onKeyProbeResult(probe: GatewayManager.KeyProbe) {
        if (keyCheckDone || destroyed || userStopped) return
        if (startedAtMs <= 0L) return
        val wall = System.currentTimeMillis()
        if (wall - startedAtMs < KEY_VERIFY_GRACE_MS) return
        if (!gm.isProcessAlive()) return
        when (probe) {
            GatewayManager.KeyProbe.ACCEPTED -> { keyCheckDone = true; return }
            // 超时/连接异常：无法判断，绝不因此重启健康网关
            GatewayManager.KeyProbe.UNKNOWN -> return
            GatewayManager.KeyProbe.REJECTED -> { /* 继续自愈流程 */ }
        }
        // key 仍在变更中（用户刚重置 / pumpOutput 刚采纳）→ 交给 ensureWebKeyApplied，避免重复重启。
        if (gm.webKeyChanged()) return
        if (keyHealAttempts >= KEY_HEAL_MAX) {
            if (!keyHealGaveUp) {
                keyHealGaveUp = true
                LogBus.emit("[app] 启动后校验：重启 $KEY_HEAL_MAX 次后面板仍不认当前 key，停止自愈（请查看日志或在设置里重置 key）")
            }
            keyCheckDone = true
            return
        }
        if (wall - lastKeyHealAt < KEY_HEAL_GAP_MS) return
        keyHealAttempts++
        lastKeyHealAt = wall
        LogBus.emit("[app] 启动后校验：进程活着但面板不认当前 key，重启一次使 MAGPIE_WEB_KEY 生效（第 $keyHealAttempts 次）")
        gm.restartAsync()
    }

    private fun applyState(st: GatewayStatus, portUp: Boolean, snap: RequestStats.Snapshot?) {
        try {
            // 探测成功一次就刷新「最近有响应」时刻，卡死判定据此重新计时
            if (portUp) lastPortOkAt = SystemClock.elapsedRealtime()
            val prevLines = statsSnap?.linesScanned ?: 0L
            if (snap != null) statsSnap = snap
            // usage.jsonl 出现新行 = 刚有请求进来 = 有活动 → 续 WakeLock
            val grew = (snap?.linesScanned ?: prevLines) > prevLines
            syncWake(active = grew)
            val now = System.currentTimeMillis()
            uptimeMs = when {
                st.running && startedAtMs > 0L -> maxOf(st.uptimeMs, now - startedAtMs)
                else -> st.uptimeMs
            }
            var reason: String? = null
            val next: Phase = when {
                userStopped -> Phase.STOPPED
                !st.running -> {
                    val err = st.lastError
                    if (err != null) { reason = err; Phase.ERROR } else Phase.STARTING
                }
                portUp -> Phase.RUNNING
                else -> {
                    val sinceStart = if (startedAtMs > 0L) now - startedAtMs else Long.MAX_VALUE
                    if (sinceStart < STARTING_GRACE_MS) {
                        Phase.STARTING
                    } else {
                        reason = "面板端口未响应"
                        Phase.ERROR
                    }
                }
            }
            phase = next
            phaseReason = reason
            // 徽标颜色跟着最新 phase 走（requestRefresh 里那次读的是旧 phase）
            (overlay as? OverlayBadge)?.setState(currentBadgeState())
            val c = content(st)
            maybeNotify(sigOf(c), buildNotification(c))
        } finally {
            refreshing.set(false)
        }
    }

    private fun sigOf(c: NotifContent): String = "${phase.name}|${c.title}|${c.text}|${c.sub}|${c.big}"

    // ------------------------------------------------------------------
    // 通知文案
    // ------------------------------------------------------------------

    private fun phaseLabel(): String = when (phase) {
        Phase.RUNNING -> "运行中"
        Phase.STARTING -> "启动中"
        Phase.ERROR -> "异常"
        Phase.STOPPED -> "已停止"
    }

    private fun phaseColor(): Int = when (phase) {
        Phase.RUNNING -> 0xFF2E9E5B.toInt()
        Phase.STARTING -> 0xFFE8A33D.toInt()
        Phase.ERROR -> 0xFFE5484D.toInt()
        Phase.STOPPED -> 0xFF7A8794.toInt()
    }

    private fun content(st: GatewayStatus): NotifContent {
        val s = Settings.get(this).state.value
        val host = if (s.allowLan) "0.0.0.0" else "127.0.0.1"
        val panelAddr = "$host:${s.panelPort}"
        val gwAddr = "$host:${s.gatewayPort}"
        val snap = statsSnap

        val req = snap?.req ?: 0L
        val fail = snap?.fail ?: 0L

        // 折叠态只有「标题 + 一行」，这行只放用户最关心的：今日次数，有失败才带失败数。
        // 原来无失败时这里塞 in/out token，数字一长就挤爆，token 移到展开态。
        val body = when (phase) {
            Phase.RUNNING -> if (fail > 0) "今日 $req 次 · 失败 $fail" else "今日 $req 次"
            Phase.STARTING -> "正在启动"
            Phase.ERROR -> "已中断：${shorten(phaseReason ?: st.lastError ?: "未知原因", 32)}"
            Phase.STOPPED -> "已停止"
        }

        // 副标题只留运行时长。原来放「模型 · 耗时 · 状态码」，每个字段都只有几秒时效，
        // 放在常驻通知上既占地方又没参考价值。
        val sub = if (phase == Phase.RUNNING) "已运行 ${RequestStats.fmtDur(uptimeMs)}" else ""

        // 展开态压到 3 行以内：地址一行、运行+今日一行、出错再加一行。
        // 去掉 in/out token、最近一次请求详情——常驻通知上太挤，这些进 App 看。
        val sb = StringBuilder(96)
        sb.append("面板 ").append(panelAddr).append(" · 网关 ").append(gwAddr)
        sb.append('\n').append("已运行 ").append(RequestStats.fmtDur(uptimeMs))
            .append(" · 今日 ").append(req).append(" 次")
        if (fail > 0) sb.append(" · 失败 ").append(fail)
        val err = snap?.lastError
        if (fail > 0 && err != null) {
            sb.append('\n').append("最近错误 ").append(shorten(err.model, 18))
                .append(' ').append(err.status)
        }
        if (phase == Phase.ERROR) {
            sb.append('\n').append("原因 ").append(shorten(phaseReason ?: st.lastError ?: "未知", 40))
        }
        // 标题里的「·」在部分 ROM 会被渲染成怪符号，这里改用空格分隔
        return NotifContent("magpie ${phaseLabel()}", body, sub, sb.toString())
    }

    private fun shorten(raw: String, max: Int): String {
        val t = raw.trim()
        return if (t.length <= max) t else t.take(max - 1) + "…"
    }

    // ------------------------------------------------------------------
    // 通知构建与节流
    // ------------------------------------------------------------------

    private fun buildNotification(c: NotifContent): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(c.title)
            .setContentText(c.text)
            .setSubText(c.sub)
            .setStyle(NotificationCompat.BigTextStyle().bigText(c.big).setSummaryText(c.sub))
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setColor(phaseColor())
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setLocalOnly(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(activityPi(PI_OPEN, MainActivity.PAGE_PANEL))
            .addAction(0, "面板", activityPi(PI_PANEL, MainActivity.PAGE_PANEL))
            .addAction(0, "停止", servicePi(PI_STOP, ACTION_STOP))
            .addAction(0, "重启", servicePi(PI_RESTART, ACTION_RESTART))
            .addAction(0, "日志", activityPi(PI_LOG, MainActivity.PAGE_LOG))
            .build()

    /** 内容没变不推；两次推送至少间隔 [NOTIFY_GAP_MS]。 */
    private fun maybeNotify(sig: String, note: Notification) {
        if (userStopped) return
        if (sig == lastSig && !flushScheduled) return
        pendingSig = sig
        pendingNote = note
        val gap = if (lastNotifyAt == 0L) 0L else NOTIFY_GAP_MS - (SystemClock.elapsedRealtime() - lastNotifyAt)
        if (gap <= 0L) {
            handler.removeCallbacks(flushRunnable)
            flushScheduled = false
            doFlush()
        } else if (!flushScheduled) {
            flushScheduled = true
            handler.postDelayed(flushRunnable, gap)
        }
    }

    private fun doFlush() {
        val note = pendingNote ?: return
        val sig = pendingSig
        pendingNote = null
        if (userStopped || sig == lastSig) return
        lastSig = sig
        lastNotifyAt = SystemClock.elapsedRealtime()
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled() && !notifBlockedLogged) {
            notifBlockedLogged = true
            LogBus.emit("[app] 通知权限未开启，通知栏信息不可见（去系统设置里允许通知）")
        }
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, note)
        } catch (e: Exception) {
            // 通知推不出去（渠道被删/权限被撤）时通知栏会「卡住不动」，必须留痕
            LogBus.emit("[app] 通知更新失败: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** 首次推前台通知（无数据时的「启动中」态），之后的更新走 maybeNotify。 */
    private fun promoteForeground() {
        val note = buildNotification(content(gm.status.value))
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startForeground(
                    NOTIF_ID, note,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } catch (e: Exception) {
                // API 34 上带 type 的 startForeground 可能被拒（类型未在清单声明等），
                // 退到不带 type 的重载；两条都失败才是真的起不来，要留痕。
                LogBus.emit("[app] 带类型的 startForeground 被拒（${e.javaClass.simpleName}），回退到兼容调用")
                try {
                    startForeground(NOTIF_ID, note)
                } catch (e2: Exception) {
                    LogBus.emit("[app] startForeground 失败: ${e2.javaClass.simpleName}: ${e2.message}")
                }
            }
        } else {
            startForeground(NOTIF_ID, note)
        }
        // 成功进入前台后复位：以后若再遇到 FGS 被拒，仍允许再重试一次。
        runCatching { fgRetryOnce.set(false) }
    }

    /**
     * 指向 MainActivity 的 PendingIntent。
     * [page] 非空时带 `page` extra（log / panel / home），MainActivity 在 onCreate/onNewIntent 里消费；
     * 传 null 就是默认进首页。
     * FLAG_ACTIVITY_SINGLE_TOP：Activity 已存在时不重建，走 onNewIntent，导航由 Compose 完成。
     * FLAG_IMMUTABLE：Android 12+ 强制要求，且不经过 broadcast 中转（无 trampoline 问题）。
     */
    private fun activityPi(code: Int, page: String? = null): PendingIntent {
        val i = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (page != null) putExtra(MainActivity.EXTRA_PAGE, page)
        }
        return PendingIntent.getActivity(
            this, code, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun servicePi(code: Int, action: String): PendingIntent {
        val i = Intent(this, GatewayService::class.java).setAction(action)
        return PendingIntent.getService(
            this, code, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    // ------------------------------------------------------------------
    // 渠道 / WakeLock / 常驻悬浮窗
    // ------------------------------------------------------------------

    /**
     * 常驻透明悬浮窗（1x1、alpha=0、不接收触摸）。
     * 作用：让进程被系统判定为「可见/perceptible」，避免被后台冻结——之前实测
     * 「屏幕亮着但 App 在后台」同样会被判 cached 并冻结，只有可见 window 能挡住。
     * 需要 SYSTEM_ALERT_WINDOW 授权（设置页可一键跳转）。
     */
    /** 悬浮图标尺寸（dp）。 */
    private val overlaySizeDp = 48

    /**
     * 悬浮图标：可见的 48dp 圆形徽标（呼吸光晕 + 状态色），可拖动、单击打开 App。
     *
     * 与旧版 1×1 全透明窗口的区别：
     *  - 可见窗口同样是「perceptible」，防冻结效果不降低，而且用户能直接看到网关状态；
     *  - 去掉了 FLAG_NOT_TOUCHABLE，才能拖动/点击（代价是该区域会拦截触摸，尺寸控制在 48dp）；
     *  - 位置记在 prefs，重启后回原位。
     *
     * 需要 SYSTEM_ALERT_WINDOW 授权（设置页可一键跳转）。
     */
    private fun installOverlay() {
        if (overlay != null) {
            (overlay as? OverlayBadge)?.setState(currentBadgeState())
            return
        }
        try {
            if (!SysSettings.canDrawOverlays(this)) return
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_SYSTEM_ALERT

            val sizePx = (overlaySizeDp * resources.displayMetrics.density).toInt()
            val lp = WindowManager.LayoutParams(
                sizePx, sizePx, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                val prefs = getSharedPreferences(OVERLAY_PREF, MODE_PRIVATE)
                x = prefs.getInt(KEY_OVERLAY_X, resources.displayMetrics.widthPixels - sizePx - dpPx(8))
                y = prefs.getInt(KEY_OVERLAY_Y, dpPx(120))
            }

            val badge = OverlayBadge(this).apply {
                setState(currentBadgeState())
                setOnClickListener {
                    startActivity(Intent(this@GatewayService, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                setOnTouchListener(DragTouch(lp, sizePx))
            }

            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
            wm.addView(badge, lp)
            overlay = badge
            LogBus.emit("[app] 悬浮图标已挂载（${overlaySizeDp}dp，可拖动）")
        } catch (e: Exception) {
            LogBus.emit("[app] 悬浮图标挂载失败: ${e.message}")
        }
    }

    private fun dpPx(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun removeOverlay() {
        try {
            val v = overlay ?: return
            (getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.removeView(v)
            overlay = null
            LogBus.emit("[app] 悬浮图标已移除")
        } catch (_: Exception) { }
    }

    /** 把服务内部 Phase 映射成徽标状态。 */
    private fun currentBadgeState(): OverlayBadge.State = when (phase) {
        Phase.RUNNING -> OverlayBadge.State.RUNNING
        Phase.ERROR -> OverlayBadge.State.ERROR
        else -> OverlayBadge.State.STARTING
    }

    /**
     * 拖动 + 点击：按下记录起点，移动超过 touchSlop 才认作拖动（否则交给 onClick）。
     * 松手把最终坐标写进 prefs。
     */
    private inner class DragTouch(
        private val lp: WindowManager.LayoutParams,
        private val sizePx: Int,
    ) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false
        private val slop = dpPx(6).toFloat()

        override fun onTouch(v: View, e: android.view.MotionEvent): Boolean {
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startY = lp.y
                    dragging = false
                    return false // 交回 View 处理点击
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop)) dragging = true
                    if (dragging) {
                        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return true
                        val metrics = resources.displayMetrics
                        lp.x = (startX + dx).toInt().coerceIn(0, (metrics.widthPixels - sizePx).coerceAtLeast(0))
                        lp.y = (startY + dy).toInt().coerceIn(0, (metrics.heightPixels - sizePx).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(v, lp) }
                        return true
                    }
                    return false
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        getSharedPreferences(OVERLAY_PREF, MODE_PRIVATE).edit()
                            .putInt(KEY_OVERLAY_X, lp.x).putInt(KEY_OVERLAY_Y, lp.y).apply()
                        return true
                    }
                    return false
                }
            }
            return false
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "magpie 网关", NotificationManager.IMPORTANCE_LOW).apply {
                description = "保持 magpie 本地网关运行，并显示今日请求与最近一次调用"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    /**
     * 悬浮窗保活已移除：不再靠「常驻小窗」维持后台（按用户要求，也避免额外权限/窗口成本）。
     * 保留空实现，避免以后误加回调用点时改变行为；当前全仓 0 调用。
     */


    /**
     * PARTIAL_WAKE_LOCK 策略（原实现是「服务活着就永久持锁」，CPU 永不 suspend，是后台耗电大头）：
     *  - 省电档关闭（batterySaver=false）：行为和原来一致，无限期持锁，响应最优先；
     *  - 省电档开启（默认）：只在有活动时持锁，空闲 [WAKE_IDLE_MS]（10 分钟）后由系统的
     *    timeout 自动释放，让 CPU 真正睡下去；usage.jsonl 出现新行说明来了请求，
     *    tick 里重新续 [WAKE_IDLE_MS]，把「刚被调用的这段时间」护住。
     * 代价写进 NOTIFY-CHANGES.md：空闲放锁后来请求，最坏要等下一次兜底唤醒（闹钟 30min / Job 120min）
     * 才能被响应，所以默认值取 10 分钟而不是更短。
     */
    private fun syncWake(active: Boolean) {
        try {
            val w = wake ?: run {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "magpie:gateway").apply {
                    setReferenceCounted(false)
                }.also { wake = it }
            }
            // 已去掉省电档：网关在跑期间永久持 CPU 锁（没有任何「空闲释放」分支）。
            // 需求就是「挂后台随时能用」，不追求省电。
            if (!w.isHeld) w.acquire()
        } catch (_: Exception) { }
    }

    private fun releaseWake() {
        try {
            val w = wake
            if (w != null && w.isHeld) w.release()
        } catch (_: Exception) { }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION") stopForeground(true)
        }
    }

    /**
     * 服务结束时把通知撤掉，避免留下「运行中」的僵尸通知。
     * LOG_NOTIF_ID 是上一版「日志快照」通知的 id，现在不再发布，只在这里顺手清掉升级残留。
     */
    private fun cancelNotifications() {
        try {
            getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
            getSystemService(NotificationManager::class.java).cancel(LOG_NOTIF_ID)
        } catch (_: Exception) { }
    }

    companion object {
        private const val OVERLAY_PREF = "magpie_overlay"
        private const val KEY_OVERLAY_X = "x"
        private const val KEY_OVERLAY_Y = "y"
        const val CHANNEL_ID = "magpie_gateway"
        const val NOTIF_ID = 1001
        /** 旧版「日志快照」通知 id：不再发布，仅在 cancelNotifications 里清理残留。 */
        const val LOG_NOTIF_ID = 1002
        const val ACTION_STOP = "com.usemagpie.app.STOP_GATEWAY"
        const val ACTION_RESTART = "com.usemagpie.app.RESTART_GATEWAY"

        /** 看门狗周期（省电档）：30s（原 10s）。状态与通知最迟 30s 后反映。 */
        private const val WATCHDOG_MS = 30_000L

        /** 看门狗周期（响应优先档）：15s，进程死了更快发现、更快恢复。 */
        private const val WATCHDOG_RESPONSIVE_MS = 15_000L

        /** 收到「进程异常退出」回调后，提前到这么久再跑一次看门狗（首次发现即立即重启）。 */
        private const val FAST_REVIVE_DELAY_MS = 1_000L

        /** 启动后多久才开始校验面板 key（给网关 bind/初始化留时间）。 */
        private const val KEY_VERIFY_GRACE_MS = 8_000L

        /** 两次 key 自愈重启之间的最小间隔，避免重启风暴。 */
        private const val KEY_HEAL_GAP_MS = 20_000L

        /** 每次启动最多尝试几次 key 自愈（超过就停手、只留日志）。 */
        private const val KEY_HEAL_MAX = 2

        /** 两次通知推送的最小间隔：15s。 */
        private const val NOTIFY_GAP_MS = 15_000L

        /** 端口探测超时。 */
        private const val PROBE_MS = 700

        /** 刚拉起后给面板的宽限期，期内端口没起来算「启动中」而不是「异常」。 */
        private const val STARTING_GRACE_MS = 30_000L

        /** 连续稳定运行多久后重置自愈失败计数：2 分钟。 */
        private const val STABLE_MS = 2 * 60_000L

        /** 自愈退避上限：120s。第 1 次 30s，第 2 次 60s，第 3 次起 120s。 */
        private const val MAX_BACKOFF_MS = 120_000L

        /** 省电档：空闲多久后释放 PARTIAL_WAKE_LOCK。 */
        private const val WAKE_IDLE_MS = 10 * 60_000L

        /** 省电档：有活动时续期的最小间隔（tick 30s，续期不必每轮都做）。 */
        private const val WAKE_RENEW_MS = 2 * 60_000L

        /** 外来 magpie 占端口告警的最小间隔，防止每 30s 刷一条日志。 */
        private const val FOREIGN_WARN_GAP_MS = 10 * 60_000L

        /** 进程活着但面板连续多久探测不到 → 判定卡死并重启（5 分钟，够容忍高负载/慢响应）。 */
        private const val UNRESPONSIVE_MS = 5 * 60_000L

        /** 两次「卡死重启」之间的最小间隔（10 分钟），避免重启风暴。 */
        private const val UNRESPONSIVE_RESTART_GAP = 10 * 60_000L

        /** 直起子进程后是否已重试过恢复前台服务（只重试一次，防死循环）。 */
        private val fgRetryOnce = java.util.concurrent.atomic.AtomicBoolean(false)

        private const val PI_OPEN = 0
        private const val PI_STOP = 1
        private const val PI_RESTART = 2
        private const val PI_PANEL = 3
        private const val PI_LOG = 4

        fun start(context: Context) {
            // 用户上次主动停止过：忽略「后台线程里的自动拉起」（典型是 App.onCreate 的
            // magpie-autostart 后台线程）。主线程调用（用户点启动/磁贴/通知）仍然放行，
            // 这样既尊重「停止后不自启」，又保证用户手动启动随时可用。
            if (KeepAlive.isUserStopped(context) && Looper.myLooper() != Looper.getMainLooper()) {
                LogBus.emit("[app] 用户已主动停止网关，忽略后台线程的自动拉起")
                return
            }
            val i = Intent(context, GatewayService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i) else context.startService(i)
            } catch (e: Exception) {
                // ForegroundServiceStartNotAllowedException（Android 12+ 后台限制）等：
                // 【恢复修复 P0-2】除了留痕，立刻降级为「直接拉起网关子进程」兜底——
                // 即使 FGS 起不来，网关也能先服务（后续闹钟/Job 再补前台服务与看门狗）。
                LogBus.emit("[app] 启动前台服务被拒（${e.javaClass.simpleName}: ${e.message}），降级直起网关子进程兜底")
                try {
                    Thread({
                        try { GatewayManager.get(context).start() }
                        catch (e2: Exception) { LogBus.emit("[app] 直起网关也失败: ${e2.javaClass.simpleName}: ${e2.message}") }
                        // 【P1-3】直起的子进程没有前台保护，可能约 1 分钟被回收。
                        // 等 2 秒再试一次 startForegroundService（只重试一次，避免死循环）：
                        // 后台限制常是瞬时的，恢复成 FGS 后才有真正的常驻保护。
                        if (fgRetryOnce.compareAndSet(false, true)) {
                            try { Thread.sleep(2000) } catch (_: InterruptedException) {}
                            runCatching {
                                val i2 = Intent(context, GatewayService::class.java)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                                    context.startForegroundService(i2) else context.startService(i2)
                                LogBus.emit("[app] 已重试恢复前台服务（直起子进程后）")
                            }.onFailure { LogBus.emit("[app] 重试恢复前台服务失败: ${it.javaClass.simpleName}") }
                        }
                    }, "magpie-direct-start").apply { priority = Thread.MIN_PRIORITY }.start()
                } catch (_: Throwable) {}
            }
        }
        fun stop(context: Context) {
            try {
                context.startService(Intent(context, GatewayService::class.java).setAction(ACTION_STOP))
            } catch (e: Exception) {
                // 后台 startService 被拒时不能让「停止」按钮直接崩：至少把原因写进日志。
                LogBus.emit("[app] 停止服务请求失败（${e.javaClass.simpleName}: ${e.message}）")
            }
        }
    }
}
