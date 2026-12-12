package com.usemagpie.app.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.usemagpie.app.MainActivity
import java.time.LocalDate

/**
 * 每日请求数 / 失败数超限提醒。
 *
 * 设计要点：
 *  - 数据完全复用 [RequestStats] 的今日快照，本类不解析 usage.jsonl、不改 RequestStats；
 *  - 两个上限默认 0（[Settings.Snapshot.dailyReqLimit] / dailyFailLimit），均为 0 时
 *    [check] 是纯空操作，现有行为完全不变；
 *  - 通知用独立 id [LIMIT_NOTIF_ID]，不覆盖 GatewayService 的常驻通知 1001；
 *  - 去重：以「日期 + 阈值类型 + 阈值」为 key 写进 SharedPreferences，同一天同一阈值
 *    只提醒一次；跨天或用户改了阈值都是新的 key，会重新提醒一次。
 *  - 本类所有方法都假定调用方在 IO 线程（GatewayService.requestRefresh 的 ioScope）。
 */
class LimitWatcher(private val ctx: Context) {

    /** 供 GatewayService 在拿到快照后同步调用；不抛异常、不阻塞主线程。 */
    fun check(snap: RequestStats.Snapshot?) {
        if (snap == null) return
        val s = Settings.get(ctx).state.value
        val reqLimit = s.dailyReqLimit
        val failLimit = s.dailyFailLimit
        if (reqLimit <= 0 && failLimit <= 0) return

        val day = snap.day.toString()
        if (reqLimit > 0 && snap.req >= reqLimit) {
            notifyOnce(
                key = "$day|req|$reqLimit",
                title = "magpie 今日请求数已达上限",
                text = "今日已请求 ${snap.req} 次，达到你设置的上限 $reqLimit 次。",
            )
        }
        if (failLimit > 0 && snap.fail >= failLimit) {
            notifyOnce(
                key = "$day|fail|$failLimit",
                title = "magpie 今日失败数已达上限",
                text = "今日失败 ${snap.fail} 次，达到你设置的上限 $failLimit 次。",
            )
        }
    }

    private fun notifyOnce(key: String, title: String, text: String) {
        try {
            val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            if (sp.getBoolean(key, false)) return
            sp.edit().putBoolean(key, true).apply()

            createChannel()
            if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
                LogBus.emit("[app] 限额提醒：通知权限未开启，提醒不可见")
                return
            }
            // 点通知落到「完整面板」页：MainActivity 会消费 EXTRA_PAGE=panel
            val contentIntent = Intent(ctx, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_PAGE, MainActivity.PAGE_PANEL)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val contentPi = PendingIntent.getActivity(
                ctx,
                LIMIT_NOTIF_ID,
                contentIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val note = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentIntent(contentPi)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(true)
                .setLocalOnly(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .build()
            @Suppress("MissingPermission")
            (ctx.getSystemService(NotificationManager::class.java)).notify(LIMIT_NOTIF_ID, note)
            LogBus.emit("[app] 限额提醒已发送：$title（$text）")
        } catch (e: Exception) {
            LogBus.emit("[app] 限额提醒失败: ${e.message}")
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val ch = NotificationChannel(CHANNEL_ID, "magpie 限额提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "每日请求数 / 失败数达到你设置的上限时提醒一次"
                setShowBadge(true)
            }
            nm.createNotificationChannel(ch)
        }
    }

    companion object {
        const val LIMIT_NOTIF_ID = 1003
        private const val CHANNEL_ID = "magpie_limit"
        private const val PREF = "magpie_limit_alerts"

        @Volatile private var INSTANCE: LimitWatcher? = null
        fun get(context: Context): LimitWatcher = INSTANCE ?: synchronized(this) {
            INSTANCE ?: LimitWatcher(context.applicationContext).also { INSTANCE = it }
        }
    }
}
