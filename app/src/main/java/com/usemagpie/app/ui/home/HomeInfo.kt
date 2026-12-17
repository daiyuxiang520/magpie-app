package com.usemagpie.app.ui.home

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.usemagpie.app.R
import com.usemagpie.app.ui.theme.MagpieCard

/** Agent 接入信息：默认收起（首页更短），展开后默认掩码，点「显示」才看完整密钥。 */
@Composable
internal fun GatewayKeyCard(ui: HomeUi) {
    if (ui.gatewayKey.isBlank()) return
    val ctx = LocalContext.current
    var revealed by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var examplesOpen by remember { mutableStateOf(false) }

    MagpieCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.VpnKey, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.gateway_agent_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(
                        ui.gatewayBaseUrl,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) stringResource(R.string.common_collapse) else stringResource(R.string.common_expand),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (expanded) {
                Spacer(Modifier.height(10.dp))
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (revealed) ui.gatewayKey else mask(ui.gatewayKey),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { revealed = !revealed }, shape = TileShape, modifier = Modifier.weight(1f)) {
                        Icon(if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (revealed) stringResource(R.string.common_hide) else stringResource(R.string.common_show), style = MaterialTheme.typography.labelMedium)
                    }
                    FilledTonalButton(onClick = { copy(ctx, "gateway key", ui.gatewayKey) }, shape = TileShape, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.gateway_copy_key), style = MaterialTheme.typography.labelMedium)
                    }
                }
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = { copy(ctx, "base url", ui.gatewayBaseUrl) },
                    shape = TileShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Link, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.gateway_copy_base_url), style = MaterialTheme.typography.labelMedium)
                }
                Spacer(Modifier.height(10.dp))
                // 通用说明：这个网关不是只给某一个客户端用的，任何 OpenAI 兼容客户端都行
                Text(
                    stringResource(R.string.gateway_clients_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                // 接入示例：默认收起，避免把首页卡片撑太长
                Row(
                    Modifier.fillMaxWidth().clickable { examplesOpen = !examplesOpen },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.gateway_examples_title),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (examplesOpen) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (examplesOpen) stringResource(R.string.gateway_examples_collapse) else stringResource(R.string.gateway_examples_expand),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
                if (examplesOpen) {
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ExampleRow("Claude Code", stringResource(R.string.gateway_example_claude_how))
                            ExampleRow("Codex / Cursor / Cline", stringResource(R.string.gateway_example_codex_how))
                            ExampleRow(stringResource(R.string.gateway_example_chatbox_name), stringResource(R.string.gateway_example_chatbox_how))
                        }
                    }
                }
            }
        }
    }
}

/** 接入示例的一行：客户端名 + 填法。 */
@Composable
private fun ExampleRow(name: String, how: String) {
    Column {
        Text(
            name,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            how,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}


@Composable
internal fun Footer(ui: HomeUi, vm: HomeViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        HorizontalDivider()
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "v${ui.version} (${ui.installedCode})",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            Text(
                vm.installInfo(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

/**
 * 新版本提示卡：只有 ui.update?.hasUpdate 为真时才出现。
 * 更新包下载走 ApkInstaller，进度由 ViewModel 的 downloadProgress 持有。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UpdateCard(ui: HomeUi, vm: HomeViewModel) {
    val r = ui.update ?: return
    if (!r.hasUpdate) return
    val feed = r.feed
    var expanded by remember(r.feed?.versionCode) { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.NewReleases,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.home_update_found, feed?.versionName ?: ""),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val sizeText = feed?.size?.takeIf { it > 0 }?.let { " · ${fmtSize(it)}" } ?: ""
            Text(
                stringResource(R.string.home_update_version_line, ui.installedCode, feed?.versionCode ?: 0, sizeText),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )

            val changelog = feed?.changelog?.trim().orEmpty()
            if (changelog.isNotEmpty()) {
                val lines = changelog.lines()
                Text(
                    changelog,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = if (expanded) Int.MAX_VALUE else 4,
                    overflow = TextOverflow.Ellipsis,
                )
                if (lines.size > 4) {
                    TextButton(
                        onClick = { expanded = !expanded },
                        contentPadding = PaddingValues(0.dp),
                    ) { Text(if (expanded) stringResource(R.string.common_collapse) else stringResource(R.string.home_update_expand_all)) }
                }
            }

            val p = ui.downloadProgress
            if (p != null) {
                LinearProgressIndicator(
                    progress = { p.coerceIn(0, 100) / 100f },
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                )
                Text(
                    stringResource(R.string.home_downloading, p),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }

            ui.downloadError?.let { err ->
                Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { vm.startDownload() },
                    enabled = p == null,
                    shape = TileShape,
                    modifier = Modifier.weight(1f),
                ) { Text(if (p != null) stringResource(R.string.home_update_downloading) else stringResource(R.string.home_update_now)) }
                OutlinedButton(
                    onClick = { vm.dismissUpdate() },
                    enabled = p == null,
                    shape = TileShape,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.home_update_later)) }
            }
            if (ui.downloadProgress == 100 && ui.downloadError == null) {
                Text(
                    stringResource(R.string.home_update_done),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}
