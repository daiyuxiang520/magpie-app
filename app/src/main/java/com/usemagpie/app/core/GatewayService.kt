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
    /** 上次「外来 magpie 占端口」告警时刻（elapsedRealtime），10 分钟去抖防刷屏。 */
    private var lastForeignWarnAt = 0L

    // ---- 自愈退避状态（都在主线程读写）----
    /** 连续启动失败次数；0 = 当前无连续失败。 */
    private var consecutiveFailures = 0
    /** 最近一次发现进程退出 / 启动失败的时刻（elapsedRealtime），用于计算退避窗口。 */
    private var lastDeadAt = 0L

    /**
     * 退避时长：第 1 次失败 30s，第 2 次 60s，第 3 次及以后 120s 封顶。
     * failures=0 表示尚未失败过（首次发现进程退出，按最短 30s 等）。
     */
    private fun backoffMs(failures: Int): Long =
        minOf(WATCHDOG_MS shl failures.coerceAtMost(2), MAX_BACKOFF_MS)

    private val flushRunnable = Runnable {
        flushScheduled = false
        doFlush()
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (userStopped) return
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
                handler.postDelayed(this, WATCHDOG_MS)
                requestRefresh()
                if (screenOn()) removeOverlay() else installOverlay()
                return
            }

            // 进程死了：按退避窗口判断本轮是否真的重启。
            if (lastDeadAt == 0L) lastDeadAt = now
            val delay = backoffMs(consecutiveFailures)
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
                val ok = gm.start()
                consecutiveFailures++
                lastDeadAt = now // 重启失败后从本轮重新起算退避窗口
                if (ok) {
                    startedAtMs = System.currentTimeMillis()
                    LogBus.emit("[app] 看门狗：网关已重启（第 $consecutiveFailures 次自愈，原因：$reason）")
                    phase = Phase.STARTING
                    phaseReason = null
                } else {
                    val err = gm.status.value.lastError ?: reason
                    LogBus.emit("[app] 看门狗：重启失败（第 $consecutiveFailures 次，原因：$err）")
                    phase = Phase.ERROR
                    phaseReason = err
                }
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
        limitWatcher = LimitWatcher.get(this)
        createChannel()
        handler.postDelayed(watchdog, WATCHDOG_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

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
                GatewayTileService.requestRefresh(this)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                userStopped = false
                startedAtMs = 0L
                // 用户主动重启：视为一次人工干预，清空自愈退避状态
                consecutiveFailures = 0
                lastDeadAt = 0L
                phaseReason = null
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
                // 限额提醒：复用同一份今日快照，IO 线程同步检查（默认阈值 0 时是空操作）
                runCatching { limitWatcher.check(snap) }
                // 额度预警：自带 10 分钟节流 + 只读缓存（asked=false），不额外加压；失败静默
                runCatching { QuotaWatcher.get(this@GatewayService).check() }
                // 外来实例检测：端口有人监听、但不是我们的子进程、且不认本机面板 key
                // （典型：Termux:Boot 等自启的 magpie 每次开机生成新 key）→ 10 分钟告警一次。
                // 只记日志不重启：抢不到端口，重启也无用；关键是让用户知道根因。
                if (!gm.isProcessAlive() && gm.probePanel(PROBE_MS) && !gm.panelAcceptsOurKey(PROBE_MS)) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastForeignWarnAt > FOREIGN_WARN_GAP_MS) {
                        lastForeignWarnAt = now
                        LogBus.emit("[app] 面板端口被外部 magpie 占用且不认本机 key：旧 URL 每次开机会失效。关闭 Termux:Boot 等自启 magpie，或在设置里重置面板 key")
                    }
                }
                handler.post { applyState(st, panel || gw, snap) }
            } catch (e: Exception) {
                // 采样失败不能静默：通知栏会一直停在旧数据，没有这条日志就无从判断。
                LogBus.emit("[app] 状态采样失败: ${e.javaClass.simpleName}: ${e.message}")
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
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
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
        const val CHANNEL_ID = "magpie_gateway"
        const val NOTIF_ID = 1001
        /** 旧版「日志快照」通知 id：不再发布，仅在 cancelNotifications 里清理残留。 */
        const val LOG_NOTIF_ID = 1002
        const val ACTION_STOP = "com.usemagpie.app.STOP_GATEWAY"
        const val ACTION_RESTART = "com.usemagpie.app.RESTART_GATEWAY"

        /** 看门狗周期：30s（原 10s）。状态与通知最迟 30s 后反映。 */
        private const val WATCHDOG_MS = 30_000L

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
