package com.usemagpie.app.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.usemagpie.app.MainActivity
import java.util.concurrent.atomic.AtomicBoolean

/** 通知里显示的四种状态。 */
enum class GatewayPhase { STARTING, RUNNING, STOPPED, ERROR }

/** 通知文案四要素，也用来做「内容是否变化」的签名。 */
data class GatewayNotifyContent(
    val title: String,
    val text: String,
    val sub: String,
    val big: String,
)

/**
 * GatewayService 的通知 / 前台 / WakeLock 职责：
 * 常驻通知文案、节流推送、PendingIntent action、渠道、前台兼容调用、CPU 锁。
 *
 * 从 GatewayService 拆出时所有状态与行为逐字保留，仅把对 Service 实例的依赖收敛到构造参数。
 */
class GatewayNotifier(
    private val service: Service,
    private val handler: Handler,
) {
    // 通过轻量接口访问宿主状态，避免把 GatewayService 全部字段暴露出来。
    interface Host {
        fun isUserStopped(): Boolean
        fun status(): GatewayStatus
        fun onForegroundPromoted()
    }

    private val host: Host = service as Host

    @Volatile private var phase = GatewayPhase.STARTING
    @Volatile private var phaseReason: String? = null
    @Volatile private var statsSnap: RequestStats.Snapshot? = null
    var uptimeMs: Long = 0L
        get() = field
        set(value) { field = value }

    private var lastSig = ""
    private var lastNotifyAt = 0L
    private var pendingNote: Notification? = null
    private var pendingSig = ""
    private var flushScheduled = false
    private var notifBlockedLogged = false
    private var wake: PowerManager.WakeLock? = null

    private val flushRunnable = Runnable {
        flushScheduled = false
        doFlush()
    }

    fun setPhase(p: GatewayPhase, reason: String?) {
        phase = p
        phaseReason = reason
    }

    fun setStatsSnap(snap: RequestStats.Snapshot?) { statsSnap = snap }
    fun currentStatsSnap(): RequestStats.Snapshot? = statsSnap
    fun currentPhase(): GatewayPhase = phase

    fun cancelPending() {
        handler.removeCallbacks(flushRunnable)
        flushScheduled = false
        pendingNote = null
    }

    fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "magpie 网关", NotificationManager.IMPORTANCE_LOW).apply {
                description = "保持 magpie 本地网关运行，并显示今日请求与最近一次调用"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            service.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    fun content(st: GatewayStatus): GatewayNotifyContent {
        val s = Settings.get(service).state.value
        val hostAddr = GatewayCommon.bindHost(s.allowLan)
        val panelAddr = "$hostAddr:${s.panelPort}"
        val gwAddr = "$hostAddr:${s.gatewayPort}"
        val snap = statsSnap

        val req = snap?.req ?: 0L
        val fail = snap?.fail ?: 0L
        val body = GatewayCommon.notifBody(phase, req, fail, phaseReason ?: st.lastError)
        val sub = if (phase == GatewayPhase.RUNNING) "已运行 ${RequestStats.fmtDur(uptimeMs)}" else ""
        val big = GatewayCommon.notifBig(
            panelAddr = panelAddr,
            gwAddr = gwAddr,
            uptimeText = RequestStats.fmtDur(uptimeMs),
            req = req,
            fail = fail,
            lastErrorModel = snap?.lastError?.model,
            lastErrorStatus = snap?.lastError?.status ?: 0,
            phase = phase,
            reason = phaseReason ?: st.lastError,
        )
        // 标题里的「·」在部分 ROM 会被渲染成怪符号，这里改用空格分隔
        return GatewayNotifyContent("magpie ${GatewayCommon.phaseLabel(phase)}", body, sub, big)
    }

    fun buildNotification(c: GatewayNotifyContent): Notification =
        NotificationCompat.Builder(service, CHANNEL_ID)
            .setContentTitle(c.title)
            .setContentText(c.text)
            .setSubText(c.sub)
            .setStyle(NotificationCompat.BigTextStyle().bigText(c.big).setSummaryText(c.sub))
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setColor(GatewayCommon.phaseColor(phase))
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
    fun maybeNotify(sig: String, note: Notification) {
        if (host.isUserStopped()) return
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
        if (host.isUserStopped() || sig == lastSig) return
        lastSig = sig
        lastNotifyAt = SystemClock.elapsedRealtime()
        if (!NotificationManagerCompat.from(service).areNotificationsEnabled() && !notifBlockedLogged) {
            notifBlockedLogged = true
            LogBus.emit("[app] 通知权限未开启，通知栏信息不可见（去系统设置里允许通知）")
        }
        try {
            service.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, note)
        } catch (e: Exception) {
            // 通知推不出去（渠道被删/权限被撤）时通知栏会「卡住不动」，必须留痕
            LogBus.emit("[app] 通知更新失败: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** 首次推前台通知（无数据时的「启动中」态），之后的更新走 maybeNotify。 */
    fun promoteForeground() {
        val note = buildNotification(content(host.status()))
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                service.startForeground(
                    NOTIF_ID, note,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } catch (e: Exception) {
                // API 34 上带 type 的 startForeground 可能被拒（类型未在清单声明等），
                // 退到不带 type 的重载；两条都失败才是真的起不来，要留痕。
                LogBus.emit("[app] 带类型的 startForeground 被拒（${e.javaClass.simpleName}），回退到兼容调用")
                try {
                    service.startForeground(NOTIF_ID, note)
                } catch (e2: Exception) {
                    LogBus.emit("[app] startForeground 失败: ${e2.javaClass.simpleName}: ${e2.message}")
                }
            }
        } else {
            service.startForeground(NOTIF_ID, note)
        }
        // 成功进入前台后复位：以后若再遇到 FGS 被拒，仍允许再重试一次。
        runCatching { fgRetryOnce.set(false) }
        host.onForegroundPromoted()
    }

    /**
     * 指向 MainActivity 的 PendingIntent。
     * [page] 非空时带 `page` extra（log / panel / home），MainActivity 在 onCreate/onNewIntent 里消费；
     * FLAG_ACTIVITY_SINGLE_TOP：Activity 已存在时不重建，走 onNewIntent，导航由 Compose 完成。
     * FLAG_IMMUTABLE：Android 12+ 强制要求，且不经过 broadcast 中转（无 trampoline 问题）。
     */
    private fun activityPi(code: Int, page: String? = null): PendingIntent {
        val i = Intent(service, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (page != null) putExtra(MainActivity.EXTRA_PAGE, page)
        }
        return PendingIntent.getActivity(
            service, code, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun servicePi(code: Int, action: String): PendingIntent {
        val i = Intent(service, GatewayService::class.java).setAction(action)
        return PendingIntent.getService(
            service, code, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * 悬浮窗保活已移除：不再靠「常驻小窗」维持后台（按用户要求，也避免额外权限/窗口成本）。
     * 保留空实现，避免以后误加回调用点时改变行为；当前全仓 0 调用。
     */
    fun syncWake(active: Boolean) {
        try {
            val w = wake ?: run {
                val pm = service.getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "magpie:gateway").apply {
                    setReferenceCounted(false)
                }.also { wake = it }
            }
            // 已去掉省电档：网关在跑期间永久持 CPU 锁（没有任何「空闲释放」分支）。
            if (!w.isHeld) w.acquire()
        } catch (_: Exception) { }
    }

    fun releaseWake() {
        try {
            val w = wake
            if (w != null && w.isHeld) w.release()
        } catch (_: Exception) { }
    }

    fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            service.stopForeground(android.app.Service.STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION") service.stopForeground(true)
        }
    }

    /** 服务结束时把通知撤掉，避免留下「运行中」的僵尸通知；顺手清掉旧版日志快照通知残留。 */
    fun cancelNotifications() {
        try {
            service.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
            service.getSystemService(NotificationManager::class.java).cancel(LOG_NOTIF_ID)
        } catch (_: Exception) { }
    }

    companion object {
        const val CHANNEL_ID = "magpie_gateway"
        const val NOTIF_ID = 1001
        /** 旧版「日志快照」通知 id：不再发布，仅在 cancelNotifications 里清理残留。 */
        const val LOG_NOTIF_ID = 1002
        const val ACTION_STOP = "com.usemagpie.app.STOP_GATEWAY"
        const val ACTION_RESTART = "com.usemagpie.app.RESTART_GATEWAY"

        /** 两次通知推送的最小间隔：15s。 */
        const val NOTIFY_GAP_MS = 15_000L

        /** 直起子进程后是否已重试过恢复前台服务（只重试一次，防死循环）。 */
        val fgRetryOnce = AtomicBoolean(false)

        private const val PI_OPEN = 0
        private const val PI_STOP = 1
        private const val PI_RESTART = 2
        private const val PI_PANEL = 3
        private const val PI_LOG = 4
    }
}

/** 仅供 IDE 解析 Service 基类型（与 android.app.Service 同义，避免多一次全限定名）。 */
private typealias Service = android.app.Service
