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
 * 多层保活：
 *  1) 前台服务（GatewayService）常驻 + 服务内看门狗（20s）
 *  2) AlarmManager 精确闹钟兜底（15min）
 *  3) JobScheduler 周期任务兜底（15min，persisted 可跨重启）
 *  4) 开机 / 应用更新 / 任务移除 后自动拉起
 *  5) 引导用户关电池优化、开厂商自启动白名单
 */
object KeepAlive {

    private const val JOB_ID = 3001

    /** 注册周期任务；重复调用安全。 */
    fun scheduleJob(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return
        val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        try {
            val comp = ComponentName(context, KeepAliveJobService::class.java)
            // 周期任务不能用 setOverrideDeadline（build() 会抛 IllegalArgumentException）
            val info = JobInfo.Builder(JOB_ID, comp)
                .setPeriodic(15 * 60 * 1000L, 5 * 60 * 1000L)
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .build()
            js.schedule(info)
        } catch (_: Exception) {
            // 部分 ROM 限制 persisted 任务或周期下限，忽略即可（还有闹钟与前台服务兜底）
        }
    }

    fun cancelJob(context: Context) {
        val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        try { js.cancel(JOB_ID) } catch (_: Exception) {}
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
}

/** JobScheduler 兜底探活：网关没在跑就拉起。 */
class KeepAliveJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        val gm = GatewayManager.get(this)
        if (!gm.isProcessAlive() && !gm.probePanel(800)) {
            LogBus.emit("[app] JobScheduler 探活：网关未运行，重新拉起")
            GatewayService.start(this)
            AlarmScheduler.schedule(this)
        } else {
            gm.refreshUptime()
        }
        jobFinished(params, false)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = true
}
