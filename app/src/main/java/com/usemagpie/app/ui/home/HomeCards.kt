package com.usemagpie.app.ui.home

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.usemagpie.app.R
import com.usemagpie.app.ui.theme.MagpieCard
import com.usemagpie.app.ui.theme.MagpieStatus

/** 全局统一的卡片圆角与区块间距，避免此前 12/14/16/18/20dp 混用。 */
internal val CardShape = RoundedCornerShape(18.dp)
internal val TileShape = RoundedCornerShape(12.dp)
internal val Gap = 12.dp

/**
 * 顶部状态卡。
 * 信息层次：① 一句话结论（运行中/已停止/读取中）→ ② 两个端口通不通 → ③ 运行时长 + 今日请求。
 * 首屏未拿到快照（loaded=false）时显示「正在读取」，而不是先闪一下「网关已停止」。
 */
@Composable
internal fun StatusCard(ui: HomeUi, nav: NavController, onRetry: () -> Unit = {}) {
    val running = ui.status.running
    val firstLoad = !ui.loaded
    val accent = when {
        firstLoad -> MaterialTheme.colorScheme.onSurfaceVariant
        running -> MagpieStatus.success
        else -> MagpieStatus.warning
    }
    val container = when {
        firstLoad -> MaterialTheme.colorScheme.surfaceVariant
        running -> MagpieStatus.successContainer
        else -> MagpieStatus.warningContainer
    }

    // 运行中：图标外圈做极轻的呼吸光晕（alpha 0.28→0.08，2.4s 循环）。
    // 只在运行状态启用，停止/加载态保持静态，避免无意义耗电与视觉噪音。
    val halo = if (running && !firstLoad) {
        val t = rememberInfiniteTransition(label = "magpie-halo")
        t.animateFloat(
            initialValue = 0.28f, targetValue = 0.08f,
            animationSpec = infiniteRepeatable(
                animation = tween(1200), repeatMode = RepeatMode.Reverse,
            ), label = "halo-alpha",
        ).value
    } else 0f

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = container),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(40.dp)
                        .drawBehind {
                            if (halo > 0f) drawCircle(color = accent.copy(alpha = halo))
                        }
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (firstLoad) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = accent)
                    } else {
                        Icon(
                            if (running) Icons.Default.CheckCircle else Icons.Default.PauseCircle,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            firstLoad -> stringResource(R.string.home_status_loading)
                            running -> stringResource(R.string.home_status_running)
                            else -> stringResource(R.string.home_status_stopped)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when {
                                firstLoad -> stringResource(R.string.home_status_first_probe)
                                running -> stringResource(R.string.home_running_for, fmtUptime(ui.status.uptimeMs))
                                else -> stringResource(R.string.home_status_start_hint)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // 探活点：面板/网关各一个，绿=通 灰=不通。比原来两个端口数字更省地方，
                        // 端口号本身在「面板」「网关」入口和设置页都能看到，不必占首页。
                        if (running && ui.loaded) {
                            Spacer(Modifier.width(8.dp))
                            ProbeDot(stringResource(R.string.home_probe_panel), ui.panelReachable)
                            Spacer(Modifier.width(6.dp))
                            ProbeDot(stringResource(R.string.home_probe_gateway), ui.gatewayReachable)
                        }
                    }
                }
            }

            // 只留两格：今日请求、失败数（失败可点进明细）。
            // 原来 2×2 四格里「运行时长」和上面的「已运行 X」完全重复，两个端口号也不常看。
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                StatTile(
                    label = stringResource(R.string.home_today_requests),
                    value = when {
                        !ui.loaded -> "—"
                        ui.todayReq < 0 -> "—"
                        else -> ui.todayReq.toString()
                    },
                    ok = null,
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    label = stringResource(R.string.home_today_failed),
                    value = when {
                        !ui.loaded || ui.todayReq < 0 -> "—"
                        else -> ui.todayFail.toString()
                    },
                    ok = null,
                    modifier = Modifier.weight(1f),
                    danger = ui.loaded && ui.todayFail > 0,
                    onHintClick = { nav.navigate("failures") },
                    hint = if (ui.loaded && ui.todayFail > 0) stringResource(R.string.home_view_details) else "",
                )
            }

            ui.status.lastError?.let { err ->
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.errorContainer) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(
                                Icons.Default.ErrorOutline, null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        // 出错时给下一步动作：只显示一行红字用户不知道该干什么。
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(
                                onClick = onRetry,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp),
                            ) {
                                Text(stringResource(R.string.home_restart_gateway), style = MaterialTheme.typography.labelMedium)
                            }
                            TextButton(
                                onClick = { nav.navigate("log") },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp),
                            ) {
                                Text(stringResource(R.string.home_view_log), style = MaterialTheme.typography.labelMedium)
                            }
                            TextButton(
                                onClick = { nav.navigate("settings") },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp),
                            ) {
                                Text(stringResource(R.string.home_check_settings), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 探活小点：绿=通、橙=不通，配 2 字标签。比原来的端口数字省地方，端口号在设置页能看。 */
@Composable
internal fun ProbeDot(label: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(5.dp).clip(CircleShape)
                .background(if (ok) MagpieStatus.success else MagpieStatus.warning),
        )
        Spacer(Modifier.width(3.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
internal fun StatTile(
    label: String,
    value: String,
    ok: Boolean?,
    modifier: Modifier = Modifier,
    hint: String = "",
    onHintClick: (() -> Unit)? = null,
    danger: Boolean = false,
) {
    Surface(
        modifier = modifier,
        shape = TileShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                if (ok != null) {
                    Spacer(Modifier.width(4.dp))
                    Box(
                        Modifier.size(6.dp).clip(CircleShape)
                            .background(if (ok) MagpieStatus.success else MagpieStatus.warning),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    value,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (hint.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        // 有回调时才可点（目前只有「失败 N」传了）；只加 2dp 纵向内边距，
                        // 不改变这一行的宽度，也不把 tile 撑高（否则和同行另一格高度不一致）。
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = onHintClick != null) { onHintClick?.invoke() }
                            .padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}

/** 启停 / 重启。 */
@Composable
internal fun ControlRow(ui: HomeUi, vm: HomeViewModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Button(
            onClick = { if (ui.status.running) vm.stop() else vm.start() },
            enabled = !ui.busy,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f).height(48.dp),
            colors = if (ui.status.running) {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            } else ButtonDefaults.buttonColors(),
        ) {
            if (ui.busy) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(if (ui.status.running) Icons.Default.Stop else Icons.Default.PlayArrow, null, Modifier.size(20.dp))
            }
            Spacer(Modifier.width(6.dp))
            Text(if (ui.status.running) stringResource(R.string.home_action_stop) else stringResource(R.string.home_action_start))
        }
        OutlinedButton(
            onClick = { vm.restart() },
            enabled = !ui.busy,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f).height(48.dp),
        ) {
            Icon(Icons.Default.Refresh, null, Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.home_action_restart))
        }
    }
}


/**
 * 首页统一的「功能」入口卡：数据类（额度/预测/对比）+ 工具类（面板/供应商/用量/日志）。
 *
 * 原来这是两张卡（[DataShortcutsCard] 三行 + [EntryList] 五行），内容高度重叠、
 * 首页因此堆了 7 块卡片要一直往下滚。现在合成一张、段内用细分隔线分「数据」「工具」两段，
 * 每行统一「图标 + 标题/副标题 + ›」，视觉一致且更省高度。
 */
@Composable
internal fun HomeNavCard(nav: NavController, ui: HomeUi) {
    MagpieCard(modifier = Modifier.fillMaxWidth()) {
        Column {
            SectionLabel(stringResource(R.string.home_section_data))
            NavRow(stringResource(R.string.home_nav_accounts), stringResource(R.string.home_nav_accounts_sub), Icons.Default.Key) { nav.navigate("panelAccounts") }
            NavRow(stringResource(R.string.home_nav_forecast), stringResource(R.string.home_nav_forecast_sub), Icons.Default.Insights) { nav.navigate("panelForecast") }
            NavRow(stringResource(R.string.home_nav_compare), stringResource(R.string.home_nav_compare_sub), Icons.Default.SettingsEthernet) { nav.navigate("compare") }

            HorizontalDivider(
                Modifier.padding(start = 56.dp, top = 2.dp, bottom = 2.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )

            SectionLabel(stringResource(R.string.home_section_tools))
            NavRow(stringResource(R.string.home_nav_panel), stringResource(R.string.home_nav_panel_sub), Icons.Default.Dashboard) { nav.navigate("panelNative") }
            NavRow(stringResource(R.string.home_nav_full_panel), stringResource(R.string.home_nav_full_panel_sub), Icons.Default.Language) { nav.navigate("panel") }
            NavRow(
                stringResource(R.string.home_nav_providers),
                if (ui.providerCount > 0) stringResource(R.string.home_providers_connected, ui.providerCount) else stringResource(R.string.home_providers_manage),
                Icons.AutoMirrored.Filled.List,
            ) { nav.navigate("providers") }
            NavRow(stringResource(R.string.home_nav_plugins), stringResource(R.string.home_nav_plugins_sub), Icons.Default.Build) { nav.navigate("plugins") }
            NavRow(stringResource(R.string.home_nav_route_policy), stringResource(R.string.home_nav_route_policy_sub), Icons.AutoMirrored.Filled.List) { nav.navigate("routePolicy") }
            NavRow(stringResource(R.string.home_nav_usage), stringResource(R.string.home_nav_usage_sub), Icons.Default.BarChart) { nav.navigate("usage") }
            NavRow(stringResource(R.string.home_nav_log), stringResource(R.string.home_nav_log_sub), Icons.AutoMirrored.Filled.Article) { nav.navigate("log") }
        }
    }
}

/** 段标题：小号灰字 + 左侧留白，把一张卡里的两组入口分开。 */
@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp),
    )
}

/** 统一入口行：32dp 图标框 + 标题/副标题 + ›。 */
@Composable
private fun NavRow(title: String, sub: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(32.dp).clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(
                sub,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            Icons.Default.ChevronRight, null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}
