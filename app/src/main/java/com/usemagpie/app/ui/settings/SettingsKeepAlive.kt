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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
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
    SectionCard(icon = Icons.Default.Shield, title = "后台保活") {
        Text(
            "前台服务 + 10 秒看门狗 + 5 分钟闹钟 + JobScheduler 四层守护。缺任一项后台都可能被冻结。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "4 项系统权限的当前状态与一键跳转在下方「保活体检」卡片里。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { KeepAlive.openAutoStartSettings(ctx) }, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) {
                Text("自启动白名单", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
            OutlinedButton(onClick = { KeepAlive.openAppDetails(ctx) }, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) {
                Text("应用详情", style = MaterialTheme.typography.labelMedium, maxLines = 1)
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

    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                overlayOk = KeepAlive.canDrawOverlay(ctx)
                batteryOk = KeepAlive.isIgnoringBattery(ctx)
                alarmOk = KeepAlive.canScheduleExactAlarms(ctx)
                notifyOk = notificationsEnabled(ctx)
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    val allOk = overlayOk && batteryOk && alarmOk && notifyOk

    SectionCard(
        icon = Icons.Default.CheckCircle,
        title = "保活体检",
        hint = if (allOk) "全部就绪" else "缺一项就可能被系统冻结",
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
                    "保活配置已完成",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MagpieStatus.success,
                )
            }
        }
        HealthRow("常驻悬浮图层", "前台服务在后台持续可见", overlayOk) {
            KeepAlive.openOverlaySettings(ctx)
        }
        HealthRow("忽略电池优化", "不在白名单里会被 Doze 冻结", batteryOk) {
            openBatteryOptimizationSettings(ctx)
        }
        HealthRow("精确闹钟", "兜底闹钟需要精确调度", alarmOk) {
            openExactAlarmSettings(ctx)
        }
        HealthRow("通知权限", "前台服务通知被关会掉保活权重", notifyOk) {
            openNotificationSettings(ctx)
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
                Text("已开启", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        } else {
            TextButton(onClick = onFix) {
                Text("去开启", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

/** 通知总开关（AndroidX 封装，覆盖 4.4+）。 */
internal fun notificationsEnabled(ctx: Context): Boolean =
    NotificationManagerCompat.from(ctx).areNotificationsEnabled()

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
