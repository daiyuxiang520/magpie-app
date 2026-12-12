package com.usemagpie.app.core

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as SysSettings

/**
 * 多层保活。档位由 Settings.batterySaver 决定（默认＝省电）：
 *  1) 前台服务（GatewayService）常驻 + 服务内看门狗 10s（进程内 Handler，不产生系统唤醒）
 *  2) AlarmManager 兜底：省电 30min `setAndAllowWhileIdle`（非精确）／响应优先 5min 精确
 *  3) JobScheduler 周期任务：省电 120min(flex 30min)／响应优先 15min(flex 5min)，persisted 跨重启，
 *     只作最后一道，且用 ensureJob 幂等补齐 —— 重复 schedule 同一 JOB_ID 会让周期重新计时，
 *     旧实现每 5 分钟重排一次，Job 兜底实际上被自己拖死了。
 *  4) 开机 / 应用更新 / 解锁（仅网关不在时）后自动拉起
 *  5) 引导用户关电池优化、开厂商自启动白名单
 *
 * 空闲唤醒预算（屏幕关、网关正常）：
 *   旧：闹钟 12 次/小时 + Job 重排 12 次/小时（周期从未走完）≈ 16 次/小时
 *   新（省电）：闹钟 2 次/小时 + Job 0.5 次/小时 ≈ 2.5 次/小时
 */
object KeepAlive {

    private const val JOB_ID = 3001

    /** 省电档：持久化周期任务 120min，flex 30min → ≤0.5 次/小时。 */
    const val SAVER_JOB_PERIOD_MS = 120 * 60 * 1000L
    const val SAVER_JOB_FLEX_MS = 30 * 60 * 1000L
    /** 响应优先档：15min / flex 5min（旧值）。 */
    const val RESPONSIVE_JOB_PERIOD_MS = 15 * 60 * 1000L
    const val RESPONSIVE_JOB_FLEX_MS = 5 * 60 * 1000L

    fun jobPeriodMs(context: Context): Long =
        if (Settings.get(context).state.value.batterySaver) SAVER_JOB_PERIOD_MS else RESPONSIVE_JOB_PERIOD_MS

    fun jobFlexMs(context: Context): Long =
        if (Settings.get(context).state.value.batterySaver) SAVER_JOB_FLEX_MS else RESPONSIVE_JOB_FLEX_MS

    /** 幂等注册周期任务：已存在且参数一致就什么都不做（省一次 Binder，也避免周期被重置）。 */
    fun ensureJob(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return
        val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val period = jobPeriodMs(context)
        val flex = jobFlexMs(context)
        try {
            val existing = try { js.getPendingJob(JOB_ID) } catch (_: Exception) { null }
            if (existing != null && existing.intervalMillis == period && existing.flexMillis == flex) return
            // 周期任务不能用 setOverrideDeadline（build() 会抛 IllegalArgumentException）
            val info = JobInfo.Builder(JOB_ID, ComponentName(context, KeepAliveJobService::class.java))
                .setPeriodic(period, flex)
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .build()
            js.schedule(info)
        } catch (e: Exception) {
            // 部分 ROM 限制 persisted 任务或周期下限，忽略即可（还有闹钟与前台服务兜底）。
            // 但必须留痕：Job 排不上时用户会看到「保活不生效」，没有这条日志就查不出原因。
            LogBus.emit("[app] 周期 Job 注册失败（${e.javaClass.simpleName}: ${e.message}），依赖闹钟与前台服务兜底")
        }
    }

    /** 兼容旧调用点（App / GatewayService / BootReceiver）。 */
    fun scheduleJob(context: Context) = ensureJob(context)

    fun cancelJob(context: Context) {
        val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        try { js.cancel(JOB_ID) } catch (_: Exception) {}
    }

    /**
     * 切换省电档位后立即生效：先撤掉旧档位排的闹钟与 Job，再按新档位重排。
     * 已排的 setAndAllowWhileIdle 闹钟不会因为「改了参数」自动换档，必须 cancel 再排。
     */
    fun applyPowerProfile(context: Context) {
        try {
            AlarmScheduler.cancel(context)
            cancelJob(context)
            val st = Settings.get(context).state.value
            if (!st.autoStart) return
            AlarmScheduler.schedule(context)
            ensureJob(context)
            LogBus.emit(
                "[app] 省电档位已切换：" + (if (st.batterySaver) "省电（闹钟 30min/Job 120min）" else "响应优先（闹钟 5min/Job 15min）")
            )
        } catch (e: Exception) {
            LogBus.emit("[app] 切换省电档位失败: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** 打开厂商「自启动 / 后台运行」管理页，失败则退到应用详情。 */
    fun openAutoStartSettings(context: Context) {
        val candidates = listOf(
            // realme / OPPO ColorOS
            Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")),
            Intent().setComponent(ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity")),
            Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity")),
            // 通用「应用启动管理」
            Intent("android.intent.action.MANAGE_APP_LAUNCH_SETTINGS"),
            // 小米 / 华为
            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
            Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")),
        )
        for (i in candidates) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
                return
            } catch (_: Exception) { }
        }
        openAppDetails(context)
    }

    /** 悬浮窗权限页（常驻图层保活必需）。 */
    fun openOverlaySettings(context: Context) {
        try {
            val i = Intent(SysSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
        } catch (_: Exception) { openAppDetails(context) }
    }

    fun canDrawOverlay(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || SysSettings.canDrawOverlays(context)

    fun openAppDetails(context: Context) {
        try {
            val i = Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
        } catch (_: Exception) { }
    }

    /** 当前是否已豁免电池优化。 */
    fun isIgnoringBattery(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /** 精确闹钟权限是否已给（Android 14 上默认不给，设置页可提示）。 */
    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager ?: return false
        return try { am.canScheduleExactAlarms() } catch (_: Exception) { false }
    }
}

/** JobScheduler 兜底探活（最后一道）：网关没在跑就拉起。 */
class KeepAliveJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        val gm = GatewayManager.get(this)
        if (gm.isProcessAlive()) {
            gm.refreshUptime()
        } else if (!gm.probePanel(400)) {
            LogBus.emit("[app] JobScheduler 探活：网关未运行，重新拉起")
            GatewayService.start(this)
            AlarmScheduler.schedule(this)
        } else if (gm.panelAcceptsOurKey(400)) {
            // 端口在线且认本机 key = 自己上个进程残留，健康
            gm.refreshUptime()
        } else {
            // 端口在线但不认本机 key = 外部实例占用，不抢端口、明确告警
            LogBus.emit("[app] JobScheduler 探活：面板端口被外部 magpie 占用（不认本机 key），跳过")
        }
        jobFinished(params, false)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = true
}
