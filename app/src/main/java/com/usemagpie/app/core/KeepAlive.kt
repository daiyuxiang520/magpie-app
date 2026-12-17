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
import com.usemagpie.app.R

/**
 * 多层保活。档位由 Settings.batterySaver 决定（默认＝省电）：
 *  1) 前台服务（GatewayService）常驻 + 服务内看门狗（省电 30s／响应优先 15s，纯进程内 Handler，不产生系统唤醒）
 *  2) AlarmManager 兜底：省电 30min `setAndAllowWhileIdle`（非精确）／响应优先 5min 精确
 *  3) JobScheduler 一次性兜底：只作「前台服务 + 闹钟都没能把网关拉回」时的最后一道。
 *     不再用周期 Job，改成「一次性 + 失败退避重排」：探活失败按 10s/30s/60s/120s/300s/900s
 *     （封顶 15min）尽快重试，把恢复从 15min 拉到秒级；网关活着则重置退避、回到常规 15min。
 *     persisted 跨重启，用 ensureJob 幂等补齐（已有待执行 Job 就不动，保护正在退避的重试）。
 *  4) 开机 / 应用更新 / 解锁（仅网关不在时）后自动拉起
 *  5) 引导用户关电池优化、开厂商自启动白名单
 *
 * 空闲唤醒预算（屏幕关、网关正常）：闹钟仍为主兜底（省电 2 次/小时）；Job 仅在异常时退避提速，
 * 健康时 15min 一次（4 次/小时）。两套兜底互不替代：闹钟 2min 主救，Job 只在「只剩 Job」时提速。
 */
object KeepAlive {

    private const val JOB_ID = 3001

    // ── 「用户主动停止」的跨进程持久化标记 ────────────────────────────────
    // GatewayService 的 userStopped 只是内存变量：进程/服务重建后就丢了。原来用户点「停止」
    // 之后只要重启手机或进程被重建，BOOT_COMPLETED / MY_PACKAGE_REPLACED 又会把网关拉起来，
    // 违背「我按了停止就别再自启」。这里用一个独立 SharedPreferences 记住，开机广播/Job/切换
    // 省电档前都先看它；用户下次主动启动服务时（onStartCommand 正常路径）再清掉。
    private const val PREF = "magpie_keepalive"
    private const val KEY_USER_STOPPED = "user_stopped"

    // ── Job 一次性退避（B 改动）：失败计数与 userStopped 分开存 ──────────────
    /** 连续探活失败次数，0 = 正常（成功会重置）。 */
    private const val KEY_JOB_BACKOFF_IDX = "job_backoff_idx"

    /** 失败退避表（毫秒）：10s / 30s / 60s / 120s / 300s / 900s，封顶 15min。 */
    private val JOB_BACKOFF_MS = longArrayOf(10_000L, 30_000L, 60_000L, 120_000L, 300_000L, 900_000L)

    /** 恢复成功后的常规间隔：15min。 */
    internal const val JOB_SUCCESS_DELAY_MS = 15L * 60L * 1000L

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 用户是否在上次会话里主动点了「停止网关」。 */
    fun isUserStopped(context: Context): Boolean = try {
        prefs(context).getBoolean(KEY_USER_STOPPED, false)
    } catch (_: Exception) { false }

    fun setUserStopped(context: Context, stopped: Boolean) {
        try { prefs(context).edit().putBoolean(KEY_USER_STOPPED, stopped).apply() } catch (_: Exception) {}
    }

    /** 连续探活失败次数（0 = 正常）。 */
    private fun jobFailures(context: Context): Int = try {
        prefs(context).getInt(KEY_JOB_BACKOFF_IDX, 0).coerceIn(0, JOB_BACKOFF_MS.size)
    } catch (_: Exception) { 0 }

    /** 记录一次失败并返回本次应排的退避延迟（10s 起，900s 封顶）。 */
    internal fun recordJobFailure(context: Context): Long {
        val f = (jobFailures(context) + 1).coerceAtMost(JOB_BACKOFF_MS.size)
        try { prefs(context).edit().putInt(KEY_JOB_BACKOFF_IDX, f).apply() } catch (_: Exception) {}
        return JOB_BACKOFF_MS[(f - 1).coerceIn(0, JOB_BACKOFF_MS.size - 1)]
    }

    /** 连续成功：清零退避计数，回到 15min 常规间隔。 */
    internal fun resetJobFailures(context: Context) {
        try { prefs(context).edit().putInt(KEY_JOB_BACKOFF_IDX, 0).apply() } catch (_: Exception) {}
    }

    /** 无待执行 Job 时应采用的延迟：无失败记录 → 15min；正在退避 → 沿用当前档位。 */
    private fun currentJobDelay(context: Context): Long {
        val f = jobFailures(context)
        return if (f <= 0) JOB_SUCCESS_DELAY_MS
        else JOB_BACKOFF_MS[(f - 1).coerceIn(0, JOB_BACKOFF_MS.size - 1)]
    }

    /**
     * 幂等补齐「一次性」兜底 Job：
     *  - 用户主动停止 → 撤掉且不再装回；
     *  - 已有待执行 Job → 什么都不做（避免外部调用点反复重排，把正在退避的重试冲掉/延后）；
     *  - 否则按当前退避档（无失败记录则 15min）排一个 setMinimumLatency 的一次性 Job。
     */
    fun ensureJob(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return
        if (isUserStopped(context)) { cancelJob(context); return }
        val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        try {
            val existing = try { js.getPendingJob(JOB_ID) } catch (_: Exception) { null }
            if (existing != null) return // 已有排程：保持不动（幂等，保护退避不被打断）
        } catch (_: Exception) { }
        scheduleJobIn(context, currentJobDelay(context))
    }

    /** 兼容旧调用点（App / GatewayService / BootReceiver）：同一套幂等一次性逻辑。 */
    fun scheduleJob(context: Context) = ensureJob(context)

    /**
     * 按指定延迟（重新）排一个一次性、persisted 的兜底 Job。
     * 只由 [KeepAliveJobService.onStartJob] 在本次执行结束后调用（此时旧 Job 已不在 pending 里），
     * 因此这里不再做「已有 pending 就跳过」，而是直接覆盖排下一轮。
     */
    internal fun scheduleJobIn(context: Context, delayMs: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return
        if (isUserStopped(context)) return
        val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        try {
            val info = JobInfo.Builder(JOB_ID, ComponentName(context, KeepAliveJobService::class.java))
                .setMinimumLatency(delayMs.coerceAtLeast(0L))
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .build()
            js.schedule(info)
        } catch (e: Exception) {
            // 部分 ROM 限制 persisted 任务：忽略即可（还有闹钟与前台服务兜底），但必须留痕。
            LogBus.emit("[app] 排一次性兜底 Job 失败（${e.javaClass.simpleName}: ${e.message}），依赖闹钟与前台服务兜底")
        }
    }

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
            // 用户主动停止过：不要因为「切省电档/改设置」又把闹钟和 Job 装回去。
            if (isUserStopped(context)) return
            // 只有「关了开机自启、且网关也没在跑」才彻底不排兜底；
            // 若用户是手动启动着网关（autoStart=false 但进程在跑），仍要保留闹钟/Job，
            // 否则切一下省电档就把运行中的网关的兜底悄悄撤掉了。
            if (!st.autoStart && !GatewayManager.get(context).isProcessAlive()) return
            AlarmScheduler.schedule(context)
            ensureJob(context)
            LogBus.emit(
                "[app] 省电档位已切换：" + (if (st.batterySaver) "省电（闹钟 30min/Job 一次性退避）" else "响应优先（闹钟 2min/Job 15min）")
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

    // ── ColorOS / realme 后台冻结（「挂久了会停」的真因）─────────────────────
    //
    // ColorOS 的 cached_apps_freezer 会把后台进程冻住：被冻的进程 socket 仍 LISTEN，
    // 但不 accept，外部连接表现为超时。这时进程内的看门狗也被一起冻住，代码层救不回来，
    // 必须在系统侧把它关掉（见 README「国产 ROM 后台冻结」一节的 adb 命令）。

    /** 缓存冻结器当前值（device_default / disabled / …）；读不到返回 null（视为不适用）。 */
    fun cachedAppsFreezer(context: Context): String? = try {
        SysSettings.Global.getString(context.contentResolver, "cached_apps_freezer")
    } catch (_: Exception) { null }

    /** 冻结器是否已关（disabled，或该机型没有这个键 → 当不适用，算 OK）。 */
    fun freezerOff(context: Context): Boolean {
        val v = cachedAppsFreezer(context)
        return v == null || v == "disabled"
    }

    /**
     * 若已拿到 WRITE_SECURE_SETTINGS（用户经 Shizuku/adb 授权），自动把 ColorOS 冻结器关掉；
     * 未授权则静默跳过（不影响其它功能）。ColorOS 会时不时把该全局值改回 device_default，
     * 所以 App 启动与看门狗周期都会调用它来“自愈”。
     */
    fun autoFreezerOff(context: Context): Boolean = try {
        if (context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) false
        else {
            val cur = cachedAppsFreezer(context)
            if (cur == null || cur == "disabled") false
            else {
                SysSettings.Global.putString(context.contentResolver, "cached_apps_freezer", "disabled")
                LogBus.emit("[app] 已自动关闭 ColorOS 冻结器 cached_apps_freezer（原 $cur）")
                true
            }
        }
    } catch (e: Exception) {
        LogBus.emit("[app] 自动关闭冻结器失败: ${e.javaClass.simpleName}: ${e.message}")
        false
    }

    /** 本应用 App Standby 档位：5=ACTIVE 10=WORKING_SET 20=FREQUENT 30=RARE 40=RESTRICTED；读不到 -1。 */
    fun standbyBucket(context: Context): Int = try {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? android.app.usage.UsageStatsManager
        usm?.appStandbyBucket ?: -1
    } catch (_: Exception) { -1 }

    /** 是否已授权写安全设置（用于自动关 ColorOS 冻结器）。 */
    fun canWriteSecureSettings(context: Context): Boolean = try {
        context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) { false }

    fun notificationsEnabled(context: Context): Boolean = try {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).areNotificationsEnabled()
    } catch (_: Exception) { true }

    /** 首启体检：返回「还没配好」的保活项（人类可读）。空列表 = 全就绪。 */
    fun pendingKeepIssues(context: Context): List<String> {
        val out = ArrayList<String>()
        if (!isIgnoringBattery(context)) out += AppStrings.g(R.string.settings_keep_issue_battery)
        // 只有「这台机器确实有冻结器且还开着」才提示，避免非 ColorOS/已关闭的机器被恒报缺项
        if (!freezerOff(context)) {
            out += AppStrings.g(R.string.settings_keep_issue_freezer)
            if (!canWriteSecureSettings(context))
                out += AppStrings.g(R.string.settings_keep_issue_freezer_grant)
        }
        if (!canScheduleExactAlarms(context)) out += AppStrings.g(R.string.settings_keep_issue_exact)
        if (!notificationsEnabled(context)) out += AppStrings.g(R.string.settings_keep_issue_notify)
        return out
    }

    fun standbyLabel(b: Int): String = when (b) {
        5 -> "active"
        10 -> "working set"
        20 -> "frequent"
        30 -> "rare"
        40 -> "restricted"
        // 未 init（g 返回空串）时回退字面量，行为与旧版一致
        else -> AppStrings.g(R.string.settings_keep_issue_unknown).ifBlank { "未知/不适用" }
    }
}

/** JobScheduler 兜底探活（最后一道）：网关没在跑就拉起。 */
class KeepAliveJobService : JobService() {
    /**
     * 探活里含回环 socket / HTTP 探测（最长 ~1s），全部放在主线程会拖慢系统调度、
     * 极端情况触发 ANR。这里丢到后台线程，返回 true 表示「还在干活」，干完再 jobFinished。
     */
    override fun onStartJob(params: JobParameters?): Boolean {
        val app = applicationContext
        Thread({
            try {
                if (KeepAlive.isUserStopped(app)) {
                    // 用户主动停止：Job 可能没来得及取消（时序/持久化恢复），这里再兜一层，不自启。
                    LogBus.emit("[app] JobScheduler 探活：用户已主动停止网关，跳过拉起")
                } else {
                    val gm = GatewayManager.get(app)
                    if (gm.isProcessAlive()) {
                        gm.refreshUptime()
                        KeepAlive.resetJobFailures(app)
                        KeepAlive.scheduleJobIn(app, KeepAlive.JOB_SUCCESS_DELAY_MS)
                    } else if (!gm.probePanel(400)) {
                        LogBus.emit("[app] JobScheduler 探活：网关未运行，重新拉起")
                        GatewayService.start(app)
                        AlarmScheduler.schedule(app)
                        // 一次性 Job 跑完就不再存在，必须按退避表重排下一轮，否则 Job 兜底只生效一次。
                        val delay = KeepAlive.recordJobFailure(app)
                        LogBus.emit("[app] 兜底 Job 将在 ${delay / 1000}s 后重试探活")
                        KeepAlive.scheduleJobIn(app, delay)
                    } else if (gm.panelKeyStatus(400) != GatewayManager.KeyProbe.REJECTED) {
                        // 端口在线且认本机 key = 自己上个进程残留，健康
                        gm.refreshUptime()
                        KeepAlive.resetJobFailures(app)
                        KeepAlive.scheduleJobIn(app, KeepAlive.JOB_SUCCESS_DELAY_MS)
                    } else {
                        // 端口在线但不认本机 key = 外部实例占用，不抢端口、明确告警；仍按常规间隔继续探活
                        LogBus.emit("[app] JobScheduler 探活：面板端口被外部 magpie 占用（不认本机 key），跳过")
                        KeepAlive.scheduleJobIn(app, KeepAlive.JOB_SUCCESS_DELAY_MS)
                    }
                }
            } catch (e: Exception) {
                LogBus.emit("[app] JobScheduler 探活失败: ${e.javaClass.simpleName}: ${e.message}")
                // 探活抛异常也要把一次性 Job 链续上，否则「只剩 Job」时这条兜底就断了。
                runCatching { KeepAlive.scheduleJobIn(app, KeepAlive.JOB_SUCCESS_DELAY_MS) }
            } finally {
                jobFinished(params, false)
            }
        }, "magpie-keepalive-job").apply { priority = Thread.MIN_PRIORITY }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true
}
