package com.usemagpie.app.core

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * AlarmManager 兜底探活（跨进程唯一「快速」兜底）。
 *
 * 档位由 Settings.batterySaver 决定（当前固定为响应优先）：
 *  - 响应优先（默认，实际生效）：2 分钟一次，`setExactAndAllowWhileIdle`（有精确闹钟权限时）
 *  - 省电档（预留）：30 分钟一次，`setAndAllowWhileIdle`（非精确）
 *
 * 为什么省电档不保留精确闹钟：
 *  - targetSdk=35，SCHEDULE_EXACT_ALARM 在 Android 14+ 上默认不发，`canScheduleExactAlarms()`
 *    为 false；`setExactAndAllowWhileIdle` 会抛 SecurityException（旧 scheduleQuick 因此
 *    在没有精确闹钟权限时是静默失效的）。
 *  - Doze 下 setExactAndAllowWhileIdle / setAndAllowWhileIdle 都只允许约 每 9 分钟最多一次，
 *    两者在 Doze 里表现一致，精确闹钟还要额外吃精确闹钟配额、滥用会被系统降权。
 *    只做「兜底探活」没必要付这个代价。
 */
object AlarmScheduler {

    private const val REQ = 2001
    private const val REQ_QUICK = 2002

    /** 省电档：30 分钟（2 次/小时）。 */
    const val SAVER_INTERVAL_MS = 30 * 60 * 1000L
    /** 响应优先档：2 分钟（30 次/小时）。被杀后最快 2 分钟自动拉回，不用手动打开 App。 */
    const val RESPONSIVE_INTERVAL_MS = 2 * 60 * 1000L

    fun isSaver(context: Context): Boolean = Settings.get(context).state.value.batterySaver

    fun intervalMs(context: Context): Long =
        if (isSaver(context)) SAVER_INTERVAL_MS else RESPONSIVE_INTERVAL_MS

    /** 排下一次兜底探活；同一 REQ 重复排是幂等的（FLAG_UPDATE_CURRENT 覆盖旧的）。 */
    fun schedule(context: Context) {
        // 用户主动停止过：不要再装兜底闹钟，否则过一会儿 AlarmReceiver 又会把网关拉起来。
        if (KeepAlive.isUserStopped(context)) {
            cancel(context)
            return
        }
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pending(context)
        val triggerAt = System.currentTimeMillis() + intervalMs(context)
        val saver = isSaver(context)
        try {
            if (!saver && canExact(am)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (e: Exception) {
            // SecurityException / IllegalStateException：退到最宽松的一档
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } catch (e2: Exception) {
                // 连最宽松的都排不上（厂商限制/闹钟配额）时必须留痕，否则表现为「没有任何兜底」
                LogBus.emit("[app] 兜底闹钟排程失败（${e2.javaClass.simpleName}: ${e2.message}），仅剩前台服务/Job 兜底")
            }
        }
    }

    /**
     * 快速补拉：任务被划掉、服务被意外停止后 1-2 秒内重启（一次性，不属于周期唤醒）。
     * 这里必须先判 canScheduleExactAlarms，否则 Android 14 上直接抛异常＝补拉失效。
     */
    fun scheduleQuick(context: Context, delayMs: Long = 1500L) {
        // 用户已主动停止：不再安排任何快速补拉。
        if (KeepAlive.isUserStopped(context)) return
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = PendingIntent.getBroadcast(
            context, REQ_QUICK, Intent(context, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_QUICK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val at = System.currentTimeMillis() + delayMs
        try {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && canExact(am) ->
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ->
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                else -> am.setExact(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: Exception) {
            try {
                am.set(AlarmManager.RTC_WAKEUP, at, pi)
            } catch (e2: Exception) {
                LogBus.emit("[app] 快速补拉闹钟排程失败（${e2.javaClass.simpleName}: ${e2.message}），依赖 Job/下次启动补齐")
            }
        }
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try { am.cancel(pending(context)) } catch (_: Exception) {}
        try {
            am.cancel(
                PendingIntent.getBroadcast(
                    context, REQ_QUICK, Intent(context, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_QUICK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            )
        } catch (_: Exception) {}
    }

    private fun canExact(am: AlarmManager): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()

    private fun pending(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, REQ, Intent(context, AlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
