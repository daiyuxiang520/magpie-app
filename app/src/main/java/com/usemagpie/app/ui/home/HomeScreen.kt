package com.usemagpie.app.ui.home

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.usemagpie.app.ui.theme.MagpieStatus

/** 全局统一的卡片圆角与区块间距，避免此前 12/14/16/18/20dp 混用。 */
private val CardShape = RoundedCornerShape(18.dp)
private val TileShape = RoundedCornerShape(12.dp)
private val Gap = 12.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(nav: NavController, vm: HomeViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()

    // 只在页面 RESUMED 时轮询：切后台/息屏立即停，回前台先刷一次再续 2.5s 节奏。
    LifecycleResumeEffect(Unit) {
        vm.startPolling()
        onPauseOrDispose { vm.stopPolling() }
    }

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
            verticalArrangement = Arrangement.spacedBy(Gap),
        ) {
            Spacer(Modifier.height(4.dp))
            StatusCard(ui, nav, onRetry = { vm.restart() })
            ControlRow(ui, vm)
            UpdateCard(ui = ui, vm = vm)
            GatewayKeyCard(ui)
            EntryList(nav, ui)
            Footer(ui, vm)
            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * 顶部状态卡。
 * 信息层次：① 一句话结论（运行中/已停止/读取中）→ ② 两个端口通不通 → ③ 运行时长 + 今日请求。
 * 首屏未拿到快照（loaded=false）时显示「正在读取」，而不是先闪一下「网关已停止」。
 */
@Composable
private fun StatusCard(ui: HomeUi, nav: NavController, onRetry: () -> Unit = {}) {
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
                            firstLoad -> "正在读取网关状态"
                            running -> "网关运行中"
                            else -> "网关已停止"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when {
                                firstLoad -> "首次探测端口，约 1 秒"
                                running -> "已运行 ${fmtUptime(ui.status.uptimeMs)}"
                                else -> "点下方「启动」拉起网关"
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
                            ProbeDot("面板", ui.panelReachable)
                            Spacer(Modifier.width(6.dp))
                            ProbeDot("网关", ui.gatewayReachable)
                        }
                    }
                }
            }

            // 只留两格：今日请求、失败数（失败可点进明细）。
            // 原来 2×2 四格里「运行时长」和上面的「已运行 X」完全重复，两个端口号也不常看。
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                StatTile(
                    label = "今日请求",
                    value = when {
                        !ui.loaded -> "—"
                        ui.todayReq < 0 -> "—"
                        else -> ui.todayReq.toString()
                    },
                    ok = null,
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    label = "失败",
                    value = when {
                        !ui.loaded || ui.todayReq < 0 -> "—"
                        else -> ui.todayFail.toString()
                    },
                    ok = null,
                    modifier = Modifier.weight(1f),
                    danger = ui.loaded && ui.todayFail > 0,
                    onHintClick = { nav.navigate("failures") },
                    hint = if (ui.loaded && ui.todayFail > 0) "查看明细" else "",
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
                                Text("重启网关", style = MaterialTheme.typography.labelMedium)
                            }
                            TextButton(
                                onClick = { nav.navigate("log") },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp),
                            ) {
                                Text("查看日志", style = MaterialTheme.typography.labelMedium)
                            }
                            TextButton(
                                onClick = { nav.navigate("settings") },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp),
                            ) {
                                Text("检查设置", style = MaterialTheme.typography.labelMedium)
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
private fun ProbeDot(label: String, ok: Boolean) {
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
private fun StatTile(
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
private fun ControlRow(ui: HomeUi, vm: HomeViewModel) {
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

/** DSH Go 接入信息：默认收起（首页更短），展开后默认掩码，点「显示」才看完整密钥。 */
@Composable
private fun GatewayKeyCard(ui: HomeUi) {
    if (ui.gatewayKey.isBlank()) return
    val ctx = LocalContext.current
    var revealed by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }

    Card(modifier = Modifier.fillMaxWidth(), shape = CardShape) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.VpnKey, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("DSH Go 接入", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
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
            }
        }
    }
}

/** 四个功能入口：窄屏用整行列表（42dp 行高 + 副标题），比四个卡片更省高度也更好点。 */
@Composable
private fun EntryList(nav: NavController, ui: HomeUi) {
    val items = listOf(
        Entry("面板", "Web 控制台：网关、密钥、配置", Icons.Default.Language, "panel"),
        Entry("供应商", if (ui.providerCount > 0) "已接入 ${ui.providerCount} 个上游" else "管理上游 API Key", Icons.AutoMirrored.Filled.List, "providers"),
        Entry("用量", "请求数、tokens 与每日趋势", Icons.Default.BarChart, "usage"),
        Entry("日志", "网关实时输出", Icons.AutoMirrored.Filled.Article, "log"),
    )
    Card(modifier = Modifier.fillMaxWidth(), shape = CardShape) {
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

private data class Entry(val label: String, val sub: String, val icon: ImageVector, val route: String)

@Composable
private fun Footer(ui: HomeUi, vm: HomeViewModel) {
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
private fun UpdateCard(ui: HomeUi, vm: HomeViewModel) {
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

/** 指标格子里用的紧凑写法：窄屏 150dp 放得下，不换行。 */
private fun fmtUptimeShort(ms: Long): String {
    if (ms <= 0) return "—"
    val s = ms / 1000
    val d = s / 86400
    val h = (s % 86400) / 3600
    val m = (s % 3600) / 60
    return when {
        d > 0 -> "${d}天${h}时"
        h > 0 -> "${h}时${m}分"
        m > 0 -> "${m}分${s % 60}秒"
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
