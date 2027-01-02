package com.usemagpie.app.core

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings as SysSettings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.usemagpie.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 前台服务：持有 magpie 网关进程，保证在后台长期存活。
 *
 * 职责拆分（逻辑不变，只按职责搬家）：
 *  - 本文件：生命周期（onCreate / onStartCommand / onTaskRemoved / onDestroy）与启动动作分发；
 *  - [GatewayWatchdog]：看门狗、状态采样、自愈退避、启动后 key 校验自愈；
 *  - [GatewayNotifier]：常驻通知、节流推送、PendingIntent、渠道、前台兼容调用、WakeLock；
 *  - [GatewayCommon]：纯函数（退避、签名、文案、状态判定、退出原因等）与公共工具。
 *
 * 服务被杀时靠 START_STICKY + 闹钟 + JobScheduler 三层兜底。
 */
class GatewayService : Service(), GatewayWatchdog.Host, GatewayNotifier.Host {

    private lateinit var gm: GatewayManager
    private lateinit var stats: RequestStats
    private lateinit var limitWatcher: LimitWatcher
    private val handler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val starting = AtomicBoolean(false)

    private var userStopped = false
    /** 服务已销毁：销毁后任何延迟回调都不能再拉起网关（否则会留下无前台通知的孤儿进程）。 */
    @Volatile private var destroyed = false
    private var startedAtMs = 0L

    private lateinit var notifier: GatewayNotifier
    private lateinit var watchdog: GatewayWatchdog

    /** 悬浮图标尺寸（dp）。 */
    private val overlaySizeDp = 36

    /**
     * 常驻悬浮图标（可见圆形徽标：呼吸光晕 + 状态色，可拖动、单击打开 App）。
     * 作用：让进程被系统判定为「可见/perceptible」，避免被后台冻结。
     * 需要 SYSTEM_ALERT_WINDOW 授权（设置页可一键跳转）。
     */
    private var overlay: View? = null

    // ---- GatewayWatchdog.Host ----
    override fun gm(): GatewayManager = gm
    override fun stats(): RequestStats = stats
    override fun limitWatcher(): LimitWatcher = limitWatcher
    override fun notifier(): GatewayNotifier = notifier
    override fun isUserStopped(): Boolean = userStopped
    override fun isDestroyed(): Boolean = destroyed
    override fun isStarting(): AtomicBoolean = starting
    override fun ioLaunch(block: suspend () -> Unit) { ioScope.launch { block() } }
    override fun appContext(): Context = this
    override fun onSampleReady(st: GatewayStatus, portUp: Boolean, snap: RequestStats.Snapshot?) {
        applyState(st, portUp, snap)
    }
    override fun watchdogIntervalMs(): Long =
        GatewayCommon.watchdogIntervalMs(
            Settings.get(this).state.value.batterySaver,
            GatewayWatchdog.WATCHDOG_MS,
            GatewayWatchdog.WATCHDOG_RESPONSIVE_MS,
        )
    override fun startedAtMs(): Long = startedAtMs
    override fun setStartedAtMs(v: Long) { startedAtMs = v }
    override fun postDelayedWatchdog(delayMs: Long) { handler.postDelayed(watchdog.watchdog, delayMs) }
    override fun removeWatchdogCallbacks() { handler.removeCallbacks(watchdog.watchdog) }
    override fun requestRefresh() {
        // 徽标状态跟着 phase 走（运行中/启动中/异常），与通知文案保持一致。
        (overlay as? OverlayBadge)?.setState(currentBadgeState())
        watchdog.requestRefresh()
    }
    override fun ensureOverlay() = installOverlay()

    // ---- GatewayNotifier.Host ----
    override fun status(): GatewayStatus = gm.status.value
    override fun onForegroundPromoted() = Unit

    override fun onCreate() {
        super.onCreate()
        gm = GatewayManager.get(this)
        stats = RequestStats(this)
        limitWatcher = LimitWatcher.get(this)
        notifier = GatewayNotifier(this, handler)
        watchdog = GatewayWatchdog(handler, this)
        // 进程一死就提前触发看门狗（~1s 内恢复，而不是等下一个 30s tick）
        gm.onProcessExit = watchdog.onGatewayExit
        notifier.createChannel()
        handler.postDelayed(watchdog.watchdog, watchdogIntervalMs())
        ensureForegroundEarly()
    }

    // 服务一创建就进前台（含 START_STICKY 重建时没有 intent 的情况），
    // 与主流常驻服务一致：始终是 FGS + 常驻通知，不靠悬浮窗。
    // （放在 onStartCommand 之前，避免重建时出现“非前台”窗口被系统限制。）
    private fun ensureForegroundEarly() { runCatching { notifier.promoteForeground() } }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        // 每次「启动/重启」都重置 key 校验状态（新的进程需要重新确认一次）。
        watchdog.resetKeyVerification()

        // 进前台通知前先摆到「启动中」，避免上一轮残留的「异常」文案先闪一下
        if (action != ACTION_STOP) {
            notifier.setPhase(GatewayPhase.STARTING, null)
        }
        // 注意：**停止流程也必须先 promoteForeground 一下**。磁贴的降级路径会用
        // startForegroundService(ACTION_STOP) 下发（见 GatewayTileService），此时系统要求
        // 5 秒内必须调用过 startForeground，否则直接抛「did not then call Service.startForeground()」
        // 并 ANR/崩溃。promote 后马上 stopForeground 即可，成本可忽略。
        notifier.promoteForeground()

        when (action) {
            ACTION_STOP -> {
                userStopped = true
                // 跨进程记住「用户主动停止」：开机广播/Job/切换省电档都不再自动拉起，
                // 直到用户下次主动启动（正常启动路径会清掉这个标记）。
                KeepAlive.setUserStopped(this, true)
                LogBus.emit("[app] 用户主动停止网关：已取消闹钟/Job，开机与解锁也不再自启")
                notifier.setPhase(GatewayPhase.STOPPED, null)
                handler.removeCallbacks(watchdog.watchdog)
                notifier.cancelPending()
                removeOverlay()
                notifier.releaseWake()
                gm.stop()
                AlarmScheduler.cancel(this)
                KeepAlive.cancelJob(this)
                notifier.stopForegroundCompat()
                notifier.cancelNotifications()
                GatewayTileService.requestRefresh(this)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                userStopped = false
                KeepAlive.setUserStopped(this, false)
                startedAtMs = 0L
                // 用户主动重启：视为一次人工干预，清空自愈退避状态
                watchdog.resetBackoff()
                notifier.setPhase(GatewayPhase.STARTING, null)
                // restart() 里 stop 后要 Thread.sleep(600) 等端口释放，同步调用会卡主线程：
                // 统一走 restartAsync（内部丢 IO 线程）。
                gm.restartAsync()
                watchdog.markStarted()
                handler.removeCallbacks(watchdog.watchdog)
                handler.postDelayed(watchdog.watchdog, watchdogIntervalMs())
                requestRefresh()
                return START_STICKY
            }
        }

        userStopped = false
        // 走到这里说明是「有人主动要网关运行」（用户点启动/打开 App/兜底拉起）：清掉停止标记。
        KeepAlive.setUserStopped(this, false)
        installOverlay()
        notifier.syncWake(active = true)
        // gm.start() 会 fork ~100MB native 进程，同步跑在 onStartCommand（主线程）上会拖慢冷启动、
        // 极端情况触发 ANR。丢 IO 线程，用 starting 去重。
        if (starting.compareAndSet(false, true)) {
            notifier.setPhase(GatewayPhase.STARTING, null)
            ioScope.launch {
                val ok = runCatching { gm.start() }.getOrDefault(false)
                handler.post {
                    starting.set(false)
                    // 同上：启动过程中被停止/销毁就不留孤儿进程。
                    if (userStopped || destroyed) {
                        LogBus.emit("[app] 启动完成时服务已停止，回收本次拉起的网关进程")
                        runCatching { gm.stop() }
                    } else if (ok) {
                        watchdog.markStarted()
                        watchdog.resetKeyVerification()
                        if (notifier.currentPhase() != GatewayPhase.RUNNING) {
                            notifier.setPhase(GatewayPhase.STARTING, null)
                        }
                    } else {
                        notifier.setPhase(GatewayPhase.ERROR, gm.status.value.lastError ?: "网关启动失败")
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
        handler.removeCallbacks(watchdog.watchdog)
        notifier.cancelPending()
        ioScope.cancel()
        // 服务销毁后不再持有回调，避免单例 GatewayManager 反向持有已死的 Service 实例
        if (gm.onProcessExit === watchdog.onGatewayExit) gm.onProcessExit = null
        removeOverlay()
        notifier.releaseWake()
        if (!userStopped) {
            // 被系统回收：不主动 stop 子进程前先记录，交给外部兜底重启
            LogBus.emit("[app] 前台服务被销毁，等待兜底重启")
            AlarmScheduler.scheduleQuick(this, 2000)
        } else {
            gm.stop()
        }
        notifier.cancelNotifications()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun applyState(st: GatewayStatus, portUp: Boolean, snap: RequestStats.Snapshot?) {
        try {
            // 探测成功一次就刷新「最近有响应」时刻，卡死判定据此重新计时
            if (portUp) watchdog.markPortOk()
            val prevLines = notifier.currentStatsSnap()?.linesScanned ?: 0L
            if (snap != null) notifier.setStatsSnap(snap)
            // usage.jsonl 出现新行 = 刚有请求进来 = 有活动 → 续 WakeLock
            val grew = (snap?.linesScanned ?: prevLines) > prevLines
            notifier.syncWake(active = grew)
            val now = System.currentTimeMillis()
            notifier.uptimeMs = when {
                st.running && startedAtMs > 0L -> maxOf(st.uptimeMs, now - startedAtMs)
                else -> st.uptimeMs
            }
            val (next, reason) = watchdog.decidePhase(
                st = st,
                portUp = portUp,
                userStopped = userStopped,
                sinceStartMs = if (startedAtMs > 0L) now - startedAtMs else Long.MAX_VALUE,
            )
            notifier.setPhase(next, reason)
            // 徽标颜色跟着最新 phase 走（requestRefresh 里那次读的是旧 phase）
            (overlay as? OverlayBadge)?.setState(currentBadgeState())
            val c = notifier.content(st)
            notifier.maybeNotify(
                GatewayCommon.notifSignature(next.name, c),
                notifier.buildNotification(c),
            )
        } finally {
            watchdog.finishSample()
        }
    }


    // ------------------------------------------------------------------
    // 常驻悬浮图标（上游 v1.0.2/v1.0.5/v1.0.8 的功能，合并冲突时按上游实现保留）
    // ------------------------------------------------------------------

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
    private fun currentBadgeState(): OverlayBadge.State = when (notifier.currentPhase()) {
        GatewayPhase.RUNNING -> OverlayBadge.State.RUNNING
        GatewayPhase.ERROR -> OverlayBadge.State.ERROR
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

    companion object {
        // 四个常量被外部文件引用，保留在 GatewayService 上以避免改动范围外代码。
        private const val OVERLAY_PREF = "magpie_overlay"
        private const val KEY_OVERLAY_X = "x"
        private const val KEY_OVERLAY_Y = "y"
        const val CHANNEL_ID = GatewayNotifier.CHANNEL_ID
        const val NOTIF_ID = GatewayNotifier.NOTIF_ID
        const val LOG_NOTIF_ID = GatewayNotifier.LOG_NOTIF_ID
        const val ACTION_STOP = GatewayNotifier.ACTION_STOP
        const val ACTION_RESTART = GatewayNotifier.ACTION_RESTART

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
                GatewayCommon.startForegroundService(context, i)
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
                        if (GatewayNotifier.fgRetryOnce.compareAndSet(false, true)) {
                            try { Thread.sleep(2000) } catch (_: InterruptedException) {}
                            runCatching {
                                val i2 = Intent(context, GatewayService::class.java)
                                GatewayCommon.startForegroundService(context, i2)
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
