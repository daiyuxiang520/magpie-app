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
import android.provider.Settings as SysSettings
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.usemagpie.app.MainActivity
import com.usemagpie.app.R

/**
 * 前台服务：持有 magpie 网关进程，保证在后台长期存活。
 * 内部看门狗每 20 秒检查一次子进程，死了立即重启；
 * 服务被系统杀掉时靠 START_STICKY + 闹钟 + JobScheduler 三层兜底。
 */
class GatewayService : Service() {

    private lateinit var gm: GatewayManager
    private val handler = Handler(Looper.getMainLooper())
    private var userStopped = false
    private var wake: PowerManager.WakeLock? = null
    private var overlay: View? = null

    private val watchdog = object : Runnable {
        override fun run() {
            if (!userStopped) {
                if (!gm.isProcessAlive()) {
                    LogBus.emit("[app] 看门狗：网关进程已退出，正在重启")
                    val ok = gm.start()
                    updateNotification(ok)
                } else if (gm.webKeyChanged()) {
                    // 面板 key 被重置过：进程还活着但认的是旧 key，重启使新 key 生效
                    gm.ensureWebKeyApplied()
                } else {
                    gm.refreshUptime()
                }
                handler.postDelayed(this, WATCHDOG_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        gm = GatewayManager.get(this)
        createChannel()
        handler.postDelayed(watchdog, WATCHDOG_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notif = buildNotification(gm.status.value.running)
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startForeground(NOTIF_ID, notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } catch (_: Exception) {
                startForeground(NOTIF_ID, notif)
            }
        } else {
            startForeground(NOTIF_ID, notif)
        }
        when (intent?.action) {
            ACTION_STOP -> {
                userStopped = true
                removeOverlay()
                releaseWake()
                gm.stop()
                AlarmScheduler.cancel(this)
                KeepAlive.cancelJob(this)
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                userStopped = false
                gm.restart()
                updateNotification(gm.status.value.running)
                return START_STICKY
            }
        }
        userStopped = false
        holdWake()
        installOverlay()
        val ok = gm.start()
        updateNotification(ok)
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
        removeOverlay()
        releaseWake()
        super.onDestroy()
        if (!userStopped) {
            // 被系统回收：不主动 stop 子进程前先记录，交给外部兜底重启
            LogBus.emit("[app] 前台服务被销毁，等待兜底重启")
            AlarmScheduler.scheduleQuick(this, 2000)
        } else {
            gm.stop()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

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

    /** PARTIAL_WAKE_LOCK：锁屏/后台时保持 CPU 唤醒，网关才能持续响应。 */
    private fun holdWake() {
        try {
            if (wake == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "magpie:gateway").apply {
                    setReferenceCounted(false)
                }
            }
            val w = wake
            if (w != null && !w.isHeld) w.acquire()
        } catch (_: Exception) { }
    }

    private fun releaseWake() {
        try {
            val w = wake
            if (w != null && w.isHeld) w.release()
        } catch (_: Exception) { }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "magpie 网关", NotificationManager.IMPORTANCE_LOW).apply {
                description = "保持 magpie 本地网关运行"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(running: Boolean): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, GatewayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val restartPi = PendingIntent.getService(
            this, 2, Intent(this, GatewayService::class.java).setAction(ACTION_RESTART),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("magpie 网关")
            .setContentText(if (running) "运行中 · 点击打开面板" else "正在启动…")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(pi)
            .addAction(0, "重启", restartPi)
            .addAction(0, "停止", stopPi)
            .build()
    }

    private fun updateNotification(running: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(running))
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION") stopForeground(true)
        }
    }

    companion object {
        const val CHANNEL_ID = "magpie_gateway"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.usemagpie.app.STOP_GATEWAY"
        const val ACTION_RESTART = "com.usemagpie.app.RESTART_GATEWAY"
        private const val WATCHDOG_MS = 10_000L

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
