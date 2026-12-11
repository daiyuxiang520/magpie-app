package com.usemagpie.app.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings as SysSettings
import android.graphics.PixelFormat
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 前台服务：持有 magpie 网关进程，保证在后台长期存活。
 *
 * 三层职责：
 *  1) 进程守护：看门狗每 [WATCHDOG_MS]（30 秒）检查一次子进程，死了立即重启；
 *  2) 状态通知：通知栏常驻显示「网关状态 + 今日请求/Token + 最近一次请求」，
 *     折叠态两行，展开态（BigTextStyle）带面板/网关地址、运行时长、模型 TOP3；
 *  3) 一键操作：面板 / 停止 / 重启 / 日志 四个 action，全部走 PendingIntent + FLAG_IMMUTABLE，
 *     不做 broadcast 中转（Android 12 起禁止通知 trampoline）。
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
    private val handler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshing = AtomicBoolean(false)

    private var userStopped = false
    private var wake: PowerManager.WakeLock? = null
    private var overlay: View? = null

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
    /** 是否已经进过前台（startForeground 成功过）。 */
    private var foregroundStarted = false
    /** 本次服务实例只是被「日志」action 拉起来弹快照，退出时不要兜底重启、也不要撤通知。 */
    private var logOnlyStart = false

    private val flushRunnable = Runnable {
        flushScheduled = false
        doFlush()
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (userStopped) return
            if (!gm.isProcessAlive()) {
                LogBus.emit("[app] 看门狗：网关进程已退出，正在重启")
                val ok = gm.start()
                if (ok) {
                    startedAtMs = System.currentTimeMillis()
                } else {
                    phase = Phase.ERROR
                    phaseReason = gm.status.value.lastError ?: "网关进程未能启动"
                }
            } else if (gm.webKeyChanged()) {
                // 面板 key 被重置过：进程还活着但认的是旧 key，重启使新 key 生效
                gm.ensureWebKeyApplied()
            } else {
                gm.refreshUptime()
            }
            // 屏幕亮着时用户大概率在用手机，进程不会被冻结 → 收起悬浮窗；
            // 锁屏/息屏才挂，降低常驻 window 成本。
            if (screenOn()) removeOverlay() else installOverlay()
            requestRefresh()
            handler.postDelayed(this, WATCHDOG_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        gm = GatewayManager.get(this)
        stats = RequestStats(this)
        createChannel()
        handler.postDelayed(watchdog, WATCHDOG_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        // 「日志」action：不跳页（MainActivity 目前不处理 intent extra），
        // 直接把最近若干行网关输出摊到一条可滑掉的通知里，点了就地能看。
        if (action == ACTION_LOG) {
            showLogNotification()
            // 服务本来没在跑（正常情况点不到这个按钮）：弹完快照就撤，别顺手把网关拉起来，
            // 也留着这条通知给用户看。
            if (!foregroundStarted) {
                logOnlyStart = true
                stopSelf(startId)
            }
            return START_STICKY
        }

        // 进前台通知前先摆到「启动中」，避免上一轮残留的「异常」文案先闪一下
        if (action != ACTION_STOP) {
            phase = Phase.STARTING
            phaseReason = null
        }
        promoteForeground()

        when (action) {
            ACTION_STOP -> {
                userStopped = true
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
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                userStopped = false
                startedAtMs = 0L
                gm.restart()
                startedAtMs = System.currentTimeMillis()
                handler.removeCallbacks(watchdog)
                handler.postDelayed(watchdog, WATCHDOG_MS)
                requestRefresh()
                return START_STICKY
            }
        }

        userStopped = false
        syncWake(active = true)
        if (!screenOn()) installOverlay()
        val ok = gm.start()
        if (ok) {
            startedAtMs = System.currentTimeMillis()
        } else {
            phase = Phase.ERROR
            phaseReason = gm.status.value.lastError ?: "网关启动失败"
        }
        requestRefresh()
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
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(flushRunnable)
        flushScheduled = false
        pendingNote = null
        ioScope.cancel()
        removeOverlay()
        releaseWake()
        if (logOnlyStart) {
            // 只是弹了日志快照：不撤通知、不排兜底重启
            super.onDestroy()
            return
        }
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
        if (userStopped) return
        if (!refreshing.compareAndSet(false, true)) return // 上一轮还没回，跳过本轮
        ioScope.launch {
            try {
                val st = gm.status.value
                val panel = if (st.running) gm.probePanel(PROBE_MS) else false
                val gw = if (st.running && !panel) gm.probeGateway(PROBE_MS) else false
                val snap = runCatching { stats.read() }.getOrNull()
                handler.post { applyState(st, panel || gw, snap) }
            } catch (_: Exception) {
                refreshing.set(false)
            }
        }
    }

    private fun applyState(st: GatewayStatus, portUp: Boolean, snap: RequestStats.Snapshot?) {
        try {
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
        val last = snap?.last

        val body = when (phase) {
            Phase.RUNNING ->
                "今日 ${snap?.req ?: 0} 次 · in ${RequestStats.fmtTok(snap?.inTok ?: 0)} / out ${RequestStats.fmtTok(snap?.outTok ?: 0)}"
            Phase.STARTING -> "正在启动网关 · $panelAddr"
            Phase.ERROR -> "已中断：${shorten(phaseReason ?: st.lastError ?: "未知原因", 42)}"
            Phase.STOPPED -> "已停止 · 点击回到面板"
        }

        val sub = when {
            phase == Phase.RUNNING && last != null ->
                "${shorten(last.model, 18)} · ${last.ms}ms · ${last.status}"
            phase == Phase.STARTING -> "进程拉起中，通常 3~8 秒"
            else -> "$panelAddr · 已运行 ${RequestStats.fmtDur(uptimeMs)}"
        }

        val sb = StringBuilder(256)
        sb.append("状态：").append(phaseLabel())
        if (st.pid > 0) sb.append("（pid ").append(st.pid).append("）")
        sb.append('\n')
        sb.append("面板：").append(panelAddr).append("    网关：").append(gwAddr).append('\n')
        sb.append("已运行：").append(RequestStats.fmtDur(uptimeMs)).append('\n')
        sb.append("今日：").append(snap?.req ?: 0).append(" 次请求 / ")
            .append(RequestStats.fmtTok(snap?.inTok ?: 0)).append(" in / ")
            .append(RequestStats.fmtTok(snap?.outTok ?: 0)).append(" out / ")
            .append(snap?.fail ?: 0).append(" 错误").append('\n')
        sb.append("最近：").append(
            last?.let {
                "${shorten(it.model, 20)} · ${it.provider.ifBlank { "-" }} · ${it.ms}ms · ${it.status}"
            } ?: "暂无请求",
        )
        val top = snap?.topModels.orEmpty()
        if (top.isNotEmpty()) {
            sb.append('\n').append("模型 TOP：")
                .append(top.joinToString(" · ") { "${shorten(it.model, 16)} ${it.req}" })
        }
        if (phase == Phase.ERROR) {
            sb.append('\n').append("原因：").append(shorten(phaseReason ?: st.lastError ?: "未知", 60))
        }
        return NotifContent("magpie · ${phaseLabel()}", body, sub, sb.toString())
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
            .setContentIntent(activityPi(PI_OPEN))
            .addAction(0, "面板", activityPi(PI_PANEL))
            .addAction(0, "停止", servicePi(PI_STOP, ACTION_STOP))
            .addAction(0, "重启", servicePi(PI_RESTART, ACTION_RESTART))
            .addAction(0, "日志", servicePi(PI_LOG, ACTION_LOG))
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
        } catch (_: Exception) {
        }
    }

    /** 首次推前台通知（无数据时的「启动中」态），之后的更新走 maybeNotify。 */
    private fun promoteForeground() {
        val note = buildNotification(content(gm.status.value))
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startForeground(
                    NOTIF_ID, note,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } catch (_: Exception) {
                startForeground(NOTIF_ID, note)
            }
        } else {
            startForeground(NOTIF_ID, note)
        }
        foregroundStarted = true
    }

    /**
     * 「日志」action：把最近 [LOG_TAIL_LINES] 行网关输出摊进一条可滑掉的通知。
     * 不依赖任何 UI 改动，也不需要 MainActivity 处理 intent。
     */
    private fun showLogNotification() {
        val all = LogBus.snapshot()
        val tail = if (all.size > LOG_TAIL_LINES) all.takeLast(LOG_TAIL_LINES) else all
        val text = if (tail.isEmpty()) "暂无日志输出" else tail.joinToString("\n")
        val note = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("magpie 日志 · 最近 ${tail.size} 行")
            .setContentText(if (tail.isEmpty()) "暂无日志输出" else tail.last())
            .setSubText("网关输出快照，可滑掉")
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setShowWhen(false)
            .setSilent(true)
            .setColor(0xFF4A80C0.toInt())
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(activityPi(PI_OPEN))
            .build()
        try {
            getSystemService(NotificationManager::class.java).notify(LOG_NOTIF_ID, note)
        } catch (_: Exception) {
        }
    }

    private fun activityPi(code: Int): PendingIntent {
        val i = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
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
    // 渠道 / 悬浮窗 / WakeLock（原有逻辑保持不变）
    // ------------------------------------------------------------------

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
     * 常驻透明悬浮窗（1x1、alpha=0、不接收触摸）。
     * 作用：让进程被系统判定为「可见」，避免被后台冻结/速冻——这是 WorkBuddy2API 的第三层保活。
     * 需要 SYSTEM_ALERT_WINDOW 授权（设置页可一键跳转）。
     */
    private fun installOverlay() {
        if (overlay != null) return
        try {
            if (!SysSettings.canDrawOverlays(this)) return
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
            val lp = WindowManager.LayoutParams(
                1, 1, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0; y = 0
            }
            val v = View(this).apply { alpha = 0f }
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
            wm.addView(v, lp)
            overlay = v
            LogBus.emit("[app] 常驻悬浮窗已挂载（防冻结）")
        } catch (e: Exception) {
            LogBus.emit("[app] 悬浮窗挂载失败: ${e.message}")
        }
    }

    private fun removeOverlay() {
        try {
            val v = overlay ?: return
            (getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.removeView(v)
            overlay = null
            LogBus.emit("[app] 常驻悬浮窗已移除")
        } catch (_: Exception) { }
    }

    /** 屏幕是否亮着（亮着 = 用户可能在用，后台冻结风险低）。 */
    private fun screenOn(): Boolean = try {
        (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
    } catch (_: Exception) {
        true
    }

    private fun batterySaverOn(): Boolean = try {
        Settings.get(this).state.value.batterySaver
    } catch (_: Exception) {
        true
    }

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
            if (!batterySaverOn()) {
                if (!w.isHeld) w.acquire()
                return
            }
            val now = SystemClock.elapsedRealtime()
            if (!w.isHeld) {
                // 锁已因空闲超时释放：刚被唤醒时先补一段窗口，别立刻又睡回去
                w.acquire(WAKE_IDLE_MS)
                lastWakeRenewAt = now
                return
            }
            if (active && now - lastWakeRenewAt > WAKE_RENEW_MS) {
                // 续期：acquire(timeout) 不会延长已持有的锁，只能 release + acquire
                w.release()
                w.acquire(WAKE_IDLE_MS)
                lastWakeRenewAt = now
            }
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

    /** 服务结束时把两条通知都撤掉，避免留下「运行中」的僵尸通知。 */
    private fun cancelNotifications() {
        try {
            getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
            getSystemService(NotificationManager::class.java).cancel(LOG_NOTIF_ID)
        } catch (_: Exception) { }
    }

    companion object {
        const val CHANNEL_ID = "magpie_gateway"
        const val NOTIF_ID = 1001
        const val LOG_NOTIF_ID = 1002
        const val ACTION_STOP = "com.usemagpie.app.STOP_GATEWAY"
        const val ACTION_RESTART = "com.usemagpie.app.RESTART_GATEWAY"

        /** 「日志」action：由本服务自己消费，弹出日志快照通知。 */
        const val ACTION_LOG = "com.usemagpie.app.SHOW_LOG"

        /** 看门狗周期：30s（原 10s）。状态与通知最迟 30s 后反映。 */
        private const val WATCHDOG_MS = 30_000L

        /** 两次通知推送的最小间隔：15s。 */
        private const val NOTIFY_GAP_MS = 15_000L

        /** 端口探测超时。 */
        private const val PROBE_MS = 700

        /** 刚拉起后给面板的宽限期，期内端口没起来算「启动中」而不是「异常」。 */
        private const val STARTING_GRACE_MS = 30_000L

        /** 省电档：空闲多久后释放 PARTIAL_WAKE_LOCK。 */
        private const val WAKE_IDLE_MS = 10 * 60_000L

        /** 省电档：有活动时续期的最小间隔（tick 30s，续期不必每轮都做）。 */
        private const val WAKE_RENEW_MS = 2 * 60_000L

        /** 「日志」action 摊出来的行数。 */
        private const val LOG_TAIL_LINES = 14

        private const val PI_OPEN = 0
        private const val PI_STOP = 1
        private const val PI_RESTART = 2
        private const val PI_PANEL = 3
        private const val PI_LOG = 4

        fun start(context: Context) {
            val i = Intent(context, GatewayService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i) else context.startService(i)
            } catch (_: Exception) {
                // ForegroundServiceStartNotAllowedException 等：留给闹钟/JobScheduler 兜底
            }
        }
        fun stop(context: Context) {
            context.startService(Intent(context, GatewayService::class.java).setAction(ACTION_STOP))
        }
    }
}
