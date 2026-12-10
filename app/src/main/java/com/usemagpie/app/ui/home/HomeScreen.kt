package com.usemagpie.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController

private val Green = Color(0xFF2E7D32)
private val GreenSoft = Color(0xFFE8F5E9)
private val Amber = Color(0xFFEF6C00)
private val AmberSoft = Color(0xFFFFF3E0)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(nav: NavController, vm: HomeViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("magpie", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { vm.checkUpdate() }, enabled = !ui.checkingUpdate) {
                        if (ui.checkingUpdate) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.CloudSync, contentDescription = "检查更新")
                        }
                    }
                    IconButton(onClick = { nav.navigate("settings") }) {
                        Icon(Icons.Default.Settings, contentDescription = "设置")
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.height(4.dp))
            HeroCard(ui)
            UpdateCard(ui = ui, vm = vm)
            ControlRow(ui, vm)
            GatewayKeyCard(ui)
            EntryGrid(nav)
            Footer(ui, vm)
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** 顶部主状态卡：一眼看清是否在跑、跑了多久、两个端口通不通。 */
@Composable
private fun HeroCard(ui: HomeUi) {
    val running = ui.status.running
    val accent = if (running) Green else Amber
    val soft = if (running) GreenSoft else AmberSoft

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = soft),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (running) Icons.Default.CheckCircle else Icons.Default.PauseCircle,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (running) "网关运行中" else "网关已停止",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (running) "已运行 ${fmtUptime(ui.status.uptimeMs)}" else "点下方「启动」拉起网关",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (ui.status.pid > 0) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                    ) {
                        Text(
                            "PID ${ui.status.pid}",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PortChip("面板", ui.status.panelPort, ui.panelReachable, Modifier.weight(1f))
                PortChip("网关", ui.status.gatewayPort, ui.gatewayReachable, Modifier.weight(1f))
                PortChip("供应商", ui.providerCount, null, Modifier.weight(1f))
            }

            ui.status.lastError?.let { err ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.ErrorOutline, null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(err, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun PortChip(label: String, value: Int, reachable: Boolean?, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (reachable != null) {
                    Spacer(Modifier.width(4.dp))
                    Box(
                        Modifier.size(6.dp).clip(CircleShape)
                            .background(if (reachable) Green else Amber),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(value.toString(), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** 启停 / 重启。 */
@Composable
private fun ControlRow(ui: HomeUi, vm: HomeViewModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Button(
            onClick = { if (ui.status.running) vm.stop() else vm.start() },
            enabled = !ui.busy,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f).height(48.dp),
            colors = if (ui.status.running) {
                ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer)
            } else ButtonDefaults.buttonColors(),
        ) {
            if (ui.busy) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(if (ui.status.running) Icons.Default.Stop else Icons.Default.PlayArrow, null, Modifier.size(20.dp))
            }
            Spacer(Modifier.width(6.dp))
            Text(if (ui.status.running) "停止" else "启动")
        }
        OutlinedButton(
            onClick = { vm.restart() },
            enabled = !ui.busy,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f).height(48.dp),
        ) {
            Icon(Icons.Default.Refresh, null, Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text("重启")
        }
    }
}

/** DSH Go 接入信息：默认掩码，点一下才显示完整密钥。 */
@Composable
private fun GatewayKeyCard(ui: HomeUi) {
    if (ui.gatewayKey.isBlank()) return
    val ctx = LocalContext.current
    var revealed by remember { mutableStateOf(false) }

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.VpnKey, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Text("DSH Go 接入", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { revealed = !revealed }) {
                    Text(if (revealed) "隐藏" else "显示")
                }
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (revealed) ui.gatewayKey else mask(ui.gatewayKey),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    ui.gatewayBaseUrl,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { copy(ctx, "gateway key", ui.gatewayKey) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("密钥")
                }
                FilledTonalButton(
                    onClick = { copy(ctx, "base url", ui.gatewayBaseUrl) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.Link, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("地址")
                }
            }
        }
    }
}

/** 四个功能入口。 */
@Composable
private fun EntryGrid(nav: NavController) {
    val items = listOf(
        Entry("面板", Icons.Default.Language, "panel"),
        Entry("供应商", Icons.AutoMirrored.Filled.List, "providers"),
        Entry("用量", Icons.Default.BarChart, "usage"),
        Entry("日志", Icons.Default.Article, "log"),
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { e ->
                    Card(
                        onClick = { nav.navigate(e.route) },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(e.icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(20.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(e.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.weight(1f))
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
    }
}

private data class Entry(val label: String, val icon: ImageVector, val route: String)

@Composable
private fun Footer(ui: HomeUi, vm: HomeViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        HorizontalDivider()
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "v${ui.version} (${ui.installedCode})",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(
                vm.installInfo(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
private fun UpdateCard(ui: HomeUi, vm: HomeViewModel) {
    val r = ui.update ?: return
    if (!r.hasUpdate) return
    val feed = r.feed
    var expanded by remember(r.feed?.versionCode) { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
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
                Box(
                    Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                        .background(MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.15f)),
                ) {
                    Box(
                        Modifier.fillMaxWidth(p.coerceIn(0, 100) / 100f).fillMaxHeight()
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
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
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) { Text(if (p != null) "下载中…" else "立即更新") }
                OutlinedButton(
                    onClick = { vm.dismissUpdate() },
                    enabled = p == null,
                    shape = RoundedCornerShape(12.dp),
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

private fun fmtSize(b: Long): String = when {
    b >= 1024L * 1024 * 1024 -> "%.1f GB".format(b / 1024.0 / 1024 / 1024)
    b >= 1024L * 1024 -> "%.1f MB".format(b / 1024.0 / 1024)
    b >= 1024L -> "%.0f KB".format(b / 1024.0)
    else -> "$b B"
}

private fun fmtUptime(ms: Long): String {
    if (ms <= 0) return "刚刚"
    val s = ms / 1000
    val d = s / 86400
    val h = (s % 86400) / 3600
    val m = (s % 3600) / 60
    return when {
        d > 0 -> "${d}天 ${h}小时"
        h > 0 -> "${h}小时 ${m}分"
        m > 0 -> "${m}分 ${s % 60}秒"
        else -> "${s}秒"
    }
}

private fun mask(k: String): String =
    if (k.length <= 12) "•".repeat(k.length)
    else k.take(11) + "•".repeat(16) + k.takeLast(4)

private fun copy(ctx: android.content.Context, label: String, text: String) {
    val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
}
