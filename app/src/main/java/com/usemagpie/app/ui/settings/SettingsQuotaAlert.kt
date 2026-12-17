package com.usemagpie.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.usemagpie.app.R
import com.usemagpie.app.core.Settings

/**
 * 额度预警设置 —— 「P2 额度预警」的配置入口。
 *
 * 一行开关（额度预警）+ 一行三选阈值（5% / 10% / 20%）。
 *  - 读：Settings.get(ctx).state（StateFlow → collectAsState，改完即时刷新）；
 *  - 写：setQuotaAlertOn / setQuotaAlertPct（setter 内部 coerceIn(5,50)）；
 *  - 开关关掉时阈值行置灰（FilterChip enabled=false，标签用 onSurfaceVariant）。
 * 真正判定与发通知在 core/QuotaWatcher（读缓存额度，非本页职责）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuotaAlertSettings() {
    val ctx = LocalContext.current
    val settings = remember { Settings.get(ctx) }
    val s by settings.state.collectAsState()

    SectionCard(icon = Icons.Default.Warning, title = stringResource(R.string.settings_quota_alert_title)) {
        ToggleRow(
            label = stringResource(R.string.settings_quota_alert_title),
            hint = stringResource(R.string.settings_quota_alert_hint),
            checked = s.quotaAlertOn,
            onChange = { settings.setQuotaAlertOn(it) },
        )
        // 阈值三选：关闭开关后整行置灰、不可点
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.settings_quota_alert_threshold),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    color = if (s.quotaAlertOn) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.settings_quota_alert_threshold_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(5, 10, 20).forEach { p ->
                    FilterChip(
                        selected = s.quotaAlertPct == p,
                        onClick = { settings.setQuotaAlertPct(p) },
                        enabled = s.quotaAlertOn,
                        label = { Text("$p%") },
                    )
                }
            }
        }
    }
}
