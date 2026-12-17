package com.usemagpie.app.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as SysSettings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.KeepAlive
import com.usemagpie.app.ui.theme.MagpieStatus

/**
 * 后台保活说明卡。
 *
 * 原来这张卡里的「电池优化豁免 / 常驻悬浮图层」两行状态已经挪进下面的「保活体检」卡
 * （和精确闹钟、通知权限放在一起，4 项一处看全）。这里保留四层守护说明和两个跳转按钮：
 * 自启动白名单（厂商 ROM 必需）与应用详情（清理缓存 / 强制停止）在体检卡里没有替代入口。
 */
@Composable
internal fun KeepAliveSection(ctx: Context) {
    SectionCard(icon = Icons.Default.Shield, title = stringResource(R.string.settings_section_keep_alive)) {
        Text(
            stringResource(R.string.settings_keep_alive_desc),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.settings_keep_alive_health_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { KeepAlive.openAutoStartSettings(ctx) }, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_autostart_whitelist), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
            OutlinedButton(onClick = { KeepAlive.openAppDetails(ctx) }, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_app_details), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

/**
 * 保活体检：悬浮图层 / 电池优化 / 精确闹钟 / 通知权限 4 项集中成一张卡。
 *
 * 状态在 ON_RESUME 时重读 —— 用户点「去开启」跳系统页、给完权限回来，数字要立刻变绿。
 */
@Composable
internal fun KeepHealthSection(ctx: Context) {
    var overlayOk by remember { mutableStateOf(KeepAlive.canDrawOverlay(ctx)) }
    var batteryOk by remember { mutableStateOf(KeepAlive.isIgnoringBattery(ctx)) }
    var alarmOk by remember { mutableStateOf(KeepAlive.canScheduleExactAlarms(ctx)) }
    var notifyOk by remember { mutableStateOf(notificationsEnabled(ctx)) }
    var freezerVal by remember { mutableStateOf(KeepAlive.cachedAppsFreezer(ctx)) }
    var standby by remember { mutableStateOf(KeepAlive.standbyBucket(ctx)) }

    /** 重新读取全部体检项（ON_RESUME 与「一键体检」按钮共用；只读，不改任何设置/申请顺序）。 */
    fun refreshAll() {
        overlayOk = KeepAlive.canDrawOverlay(ctx)
        batteryOk = KeepAlive.isIgnoringBattery(ctx)
        alarmOk = KeepAlive.canScheduleExactAlarms(ctx)
        notifyOk = notificationsEnabled(ctx)
        freezerVal = KeepAlive.cachedAppsFreezer(ctx)
        standby = KeepAlive.standbyBucket(ctx)
    }

    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refreshAll()
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    // 冻结器（cached_apps_freezer）开着时，即使其它项都就绪也会被 ColorOS 冻死，
    // 所以「全部就绪」必须把 freezer 也算进去（读不到=不阻断）。
    val freezerOk = freezerVal == null || freezerVal.equals("disabled", true)
    val allOk = overlayOk && batteryOk && alarmOk && notifyOk && freezerOk

    SectionCard(
        icon = Icons.Default.CheckCircle,
        title = stringResource(R.string.settings_section_keep_health),
        hint = if (allOk) stringResource(R.string.settings_keep_health_all_ok) else stringResource(R.string.settings_keep_health_missing),
    ) {
        if (allOk) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.CheckCircle, null,
                    tint = MagpieStatus.success,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(R.string.settings_keep_health_done),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MagpieStatus.success,
                )
            }
        }
        HealthRow(stringResource(R.string.settings_health_overlay), stringResource(R.string.settings_health_overlay_hint), overlayOk) {
            KeepAlive.openOverlaySettings(ctx)
        }
        HealthRow(stringResource(R.string.settings_health_battery), stringResource(R.string.settings_health_battery_hint), batteryOk) {
            openBatteryOptimizationSettings(ctx)
        }
        HealthRow(stringResource(R.string.settings_health_alarm), stringResource(R.string.settings_health_alarm_hint), alarmOk) {
            openExactAlarmSettings(ctx)
        }
        HealthRow(stringResource(R.string.settings_health_notify), stringResource(R.string.settings_health_notify_hint), notifyOk) {
            openNotificationSettings(ctx)
        }

        // ColorOS / realme 后台冻结：进程被冻时端口还 LISTEN 但连不上，进程内看门狗也一起冻住，
        // 代码救不回来，必须在系统侧关掉冻结器（见 README 的 adb 命令）。
        val freezerBad = stringResource(R.string.settings_freezer_bad)
        val freezerOk = freezerVal == null || freezerVal == "disabled"
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Box(
                Modifier.padding(top = 6.dp).size(8.dp)
                    .background(if (freezerOk) MagpieStatus.success else MagpieStatus.warning, RoundedCornerShape(4.dp)),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_freezer_title), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                Text(
                    stringResource(R.string.settings_freezer_status, freezerVal ?: stringResource(R.string.settings_freezer_na), KeepAlive.standbyLabel(standby)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Text(
                    if (freezerOk) stringResource(R.string.settings_freezer_ok) else freezerBad,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (freezerOk) MaterialTheme.colorScheme.onSurfaceVariant else MagpieStatus.warning,
                )
            }
        }

        // 一键体检：手动重新读取全部项并刷新状态（用户从系统页回来、或状态没及时刷新时用）。
        Spacer(Modifier.height(10.dp))
        val pendingCount = listOf(overlayOk, batteryOk, alarmOk, notifyOk, freezerOk).count { !it }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (pendingCount == 0) AppStrings.g(R.string.settings_keep_health_all_ok) else AppStrings.g(R.string.settings_keep_health_pending, pendingCount),
                style = MaterialTheme.typography.labelSmall,
                color = if (pendingCount == 0) MagpieStatus.success else MagpieStatus.warning,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { refreshAll() }, shape = RoundedCornerShape(10.dp)) {
                Text(AppStrings.g(R.string.settings_keep_health_run), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

/** 体检行：绿/橙圆点 + 名称/说明 + 右侧「去开启」（已就绪则显示禁用的「已开启」）。 */
@Composable
internal fun HealthRow(label: String, hint: String, ok: Boolean, onFix: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(8.dp)
                .background(if (ok) MagpieStatus.success else MagpieStatus.warning, RoundedCornerShape(4.dp)),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                hint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(6.dp))
        if (ok) {
            TextButton(onClick = {}, enabled = false) {
                Text(stringResource(R.string.settings_health_enabled), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        } else {
            TextButton(onClick = onFix) {
                Text(stringResource(R.string.settings_health_go_enable), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

/** 通知总开关（AndroidX 封装，覆盖 4.4+）。 */
internal fun notificationsEnabled(ctx: Context): Boolean =
    NotificationManagerCompat.from(ctx).areNotificationsEnabled()

/**
 * 「缺项 → 对应系统页 Intent」工具函数 —— 供首启体检弹窗 / 设置页逐项跳转使用（由 MainActivity 接线）。
 *
 * 只返回**当前确实缺失**、且有对应系统页的项；返回的 Intent 已带 FLAG_ACTIVITY_NEW_TASK，
 * 调用方可直接 `ctx.startActivity(intent)`，也可用 label 渲染成「每项一个按钮」。
 * 顺序按重要性：电池优化 → 精确闹钟 → 通知 → 悬浮窗。返回空列表 = 全部就绪。
 * 只读：不改变任何设置，仅描述跳转目标。
 */
internal fun issueIntents(ctx: Context): List<Pair<String, Intent>> {
    val out = ArrayList<Pair<String, Intent>>()
    val pkg = Uri.parse("package:" + ctx.packageName)
    if (!KeepAlive.isIgnoringBattery(ctx)) {
        out += AppStrings.g(R.string.settings_keep_fix_battery) to Intent(SysSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    if (!KeepAlive.canScheduleExactAlarms(ctx) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        out += AppStrings.g(R.string.settings_keep_fix_exact) to Intent(SysSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    if (!notificationsEnabled(ctx)) {
        out += AppStrings.g(R.string.settings_keep_fix_notify) to Intent(SysSettings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(SysSettings.EXTRA_APP_PACKAGE, ctx.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    if (!KeepAlive.canDrawOverlay(ctx)) {
        out += AppStrings.g(R.string.settings_keep_fix_overlay) to Intent(SysSettings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return out
}

/** 电池优化豁免：优先直接为本应用申请，失败退到列表页，再失败退应用详情。 */
internal fun openBatteryOptimizationSettings(ctx: Context) {
    try {
        ctx.startActivity(
            Intent(SysSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return
    } catch (_: Exception) { }
    try {
        ctx.startActivity(
            Intent(SysSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return
    } catch (_: Exception) { }
    KeepAlive.openAppDetails(ctx)
}

/** 精确闹钟授权页（Android 12+ 才有这个系统页，14 上默认不给）。 */
internal fun openExactAlarmSettings(ctx: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        try {
            ctx.startActivity(
                Intent(SysSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + ctx.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        } catch (_: Exception) { }
    }
    KeepAlive.openAppDetails(ctx)
}

/** 本应用的通知设置页（Android 8+），失败退到应用详情。 */
internal fun openNotificationSettings(ctx: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        try {
            ctx.startActivity(
                Intent(SysSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(SysSettings.EXTRA_APP_PACKAGE, ctx.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        } catch (_: Exception) { }
    }
    KeepAlive.openAppDetails(ctx)
}
