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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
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
                    Text("Agent 接入", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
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
                    contentDescription = if (expanded) "收起" else "展开",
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
                        Text(if (revealed) "隐藏" else "显示", style = MaterialTheme.typography.labelMedium)
                    }
                    FilledTonalButton(onClick = { copy(ctx, "gateway key", ui.gatewayKey) }, shape = TileShape, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("复制密钥", style = MaterialTheme.typography.labelMedium)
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
                    Text("复制接入地址", style = MaterialTheme.typography.labelMedium)
                }
                Spacer(Modifier.height(10.dp))
                // 通用说明：这个网关不是只给 DSH Go 用的，任何 OpenAI 兼容客户端都行
                Text(
                    "任何兼容 OpenAI 接口的客户端都能接入：DSH Go、Claude Code、Codex、Cursor、Cline、Chatbox 等",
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
                        "接入示例",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (examplesOpen) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (examplesOpen) "收起示例" else "展开示例",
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
                            ExampleRow("DSH Go", "Base URL 填上面的地址，API Key 填网关密钥")
                            ExampleRow("Claude Code", "ANTHROPIC_BASE_URL = 地址\nANTHROPIC_AUTH_TOKEN = 网关密钥")
                            ExampleRow("Codex / Cursor / Cline", "Base URL + API Key 两栏分别填地址和密钥")
                            ExampleRow("Chatbox 等桌面客户端", "API 地址选 OpenAI 兼容，填地址 + 密钥")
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

/** 四个功能入口：窄屏用整行列表（42dp 行高 + 副标题），比四个卡片更省高度也更好点。 */
@Composable
internal fun EntryList(nav: NavController, ui: HomeUi) {
    val items = listOf(
        Entry("面板", "网关、密钥、配置（原生概览）", Icons.Default.Dashboard, "panelNative"),
        Entry("完整面板", "WebView 版控制台：全部功能", Icons.Default.Language, "panel"),
        Entry("供应商", if (ui.providerCount > 0) "已接入 ${ui.providerCount} 个上游" else "管理上游 API Key", Icons.AutoMirrored.Filled.List, "providers"),
        Entry("用量", "请求数、tokens 与每日趋势", Icons.Default.BarChart, "usage"),
        Entry("日志", "网关实时输出", Icons.AutoMirrored.Filled.Article, "log"),
    )
    MagpieCard(modifier = Modifier.fillMaxWidth()) {
        Column {
            items.forEachIndexed { i, e ->
                if (i > 0) {
                    HorizontalDivider(
                        Modifier.padding(start = 56.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
                Row(
                    Modifier.fillMaxWidth().clickable { nav.navigate(e.route) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(32.dp).clip(RoundedCornerShape(9.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(e.icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1)
                        Text(
                            e.sub,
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
        }
    }
}

internal data class Entry(val label: String, val sub: String, val icon: ImageVector, val route: String)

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
                    "发现新版本 ${feed?.versionName ?: ""}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val sizeText = feed?.size?.takeIf { it > 0 }?.let { " · ${fmtSize(it)}" } ?: ""
            Text(
                "版本 ${ui.installedCode} → 新版 ${feed?.versionCode ?: 0}$sizeText",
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
                    ) { Text(if (expanded) "收起" else "展开全部") }
                }
            }

            val p = ui.downloadProgress
            if (p != null) {
                LinearProgressIndicator(
                    progress = { p.coerceIn(0, 100) / 100f },
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                )
                Text(
                    "正在下载更新包 $p%",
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
                ) { Text(if (p != null) "下载中…" else "立即更新") }
                OutlinedButton(
                    onClick = { vm.dismissUpdate() },
                    enabled = p == null,
                    shape = TileShape,
                    modifier = Modifier.weight(1f),
                ) { Text("以后再说") }
            }
            if (ui.downloadProgress == 100 && ui.downloadError == null) {
                Text(
                    "已下载完成并校验通过，正在唤起系统安装器…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}
