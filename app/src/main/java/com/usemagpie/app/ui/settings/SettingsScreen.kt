package com.usemagpie.app.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.usemagpie.app.R
import com.usemagpie.app.core.ConfigBackup
import com.usemagpie.app.core.GatewayService
import com.usemagpie.app.core.KeepAlive
import com.usemagpie.app.ui.theme.MagpieStatus
import com.usemagpie.app.ui.theme.UiPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val CardShape = RoundedCornerShape(16.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(nav: NavController, vm: SettingsViewModel = viewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var panelPort by remember(s.panelPort) { mutableStateOf(s.panelPort.toString()) }
    var gwPort by remember(s.gatewayPort) { mutableStateOf(s.gatewayPort.toString()) }
    var dailyReqLimit by remember(s.dailyReqLimit) { mutableStateOf(s.dailyReqLimit.toString()) }
    var dailyFailLimit by remember(s.dailyFailLimit) { mutableStateOf(s.dailyFailLimit.toString()) }
    val dynamicColor by UiPrefs.dynamic.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        // 长列表用 LazyColumn + 稳定 key：原来整页 Column + verticalScroll 会把 7 个分组卡片
        // 一次性全部组合并测量，开关一拨就整页重组。
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {

            // ── 端口 ──
            item(key = "ports") {
                SectionCard(icon = Icons.Default.SettingsEthernet, title = "端口", hint = "改完需重启网关生效") {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CompactField(
                            value = panelPort,
                            onChange = { panelPort = it.filter { c -> c.isDigit() } },
                            label = "面板", modifier = Modifier.weight(1f),
                        )
                        CompactField(
                            value = gwPort,
                            onChange = { gwPort = it.filter { c -> c.isDigit() } },
                            label = "网关", modifier = Modifier.weight(1f),
                        )
                    }
                    Button(
                        onClick = {
                            val pp = panelPort.toIntOrNull()
                            val gp = gwPort.toIntOrNull()
                            if (pp != null && gp != null && pp in 1024..65535 && gp in 1024..65535 && pp != gp) {
                                vm.setPanelPort(pp); vm.setGatewayPort(gp)
                                GatewayService.start(ctx)
                                scope.launch { snackbar.showSnackbar("已保存，正在应用新端口") }
                            } else {
                                scope.launch { snackbar.showSnackbar("端口需 1024-65535 且不能相同") }
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) { Text("保存并重启网关") }
                }
            }

            // ── 运行 ──
            item(key = "run") {
                SectionCard(icon = Icons.Default.PlayCircleOutline, title = "运行") {
                    ToggleRow("开机自启", "设备重启后自动拉起网关", s.autoStart) { vm.setAutoStart(it) }
                    RowDivider()
                    ToggleRow(
                        "允许局域网访问", "同网段设备可用 http://手机IP:${s.panelPort} 打开面板",
                        s.allowLan,
                    ) { vm.setAllowLan(it) }
                    RowDivider()
                    Text("限额提醒（0 = 不启用）", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CompactField(
                            value = dailyReqLimit,
                            onChange = { dailyReqLimit = it.filter { c -> c.isDigit() } },
                            label = "每日请求上限", modifier = Modifier.weight(1f),
                        )
                        CompactField(
                            value = dailyFailLimit,
                            onChange = { dailyFailLimit = it.filter { c -> c.isDigit() } },
                            label = "每日失败上限", modifier = Modifier.weight(1f),
                        )
                    }
                    Button(
                        onClick = {
                            val rl = dailyReqLimit.toIntOrNull() ?: 0
                            val fl = dailyFailLimit.toIntOrNull() ?: 0
                            if (rl in 0..1_000_000 && fl in 0..1_000_000) {
                                vm.setDailyReqLimit(rl); vm.setDailyFailLimit(fl)
                                scope.launch { snackbar.showSnackbar("限额已保存") }
                            } else {
                                scope.launch { snackbar.showSnackbar("限额需在 0-1000000 之间") }
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) { Text("保存限额") }
                }
            }

            // ── 外观 ──
            item(key = "appearance") {
                SectionCard(icon = Icons.Default.Palette, title = "外观") {
                    ToggleRow(
                        "跟随系统动态取色",
                        "Android 12+ 用壁纸取色；关闭时固定 magpie 金色",
                        dynamicColor,
                    ) { UiPrefs.setDynamicColor(ctx, it) }
                }
            }

            // ── 访问密钥 ──
            item(key = "webKey") {
                SectionCard(icon = Icons.Default.VpnKey, title = "访问密钥") {
                    KeyLine(
                        name = "面板 key",
                        value = s.webKey,
                        onCopy = { copyTo(ctx, s.webKey); scope.launch { snackbar.showSnackbar("已复制面板 key") } },
                        onReset = {
                            val k = vm.regenWeb(); copyTo(ctx, k)
                            scope.launch { snackbar.showSnackbar("已重置并复制新面板 key") }
                        },
                    )
                    Text(
                        "面板地址 http://127.0.0.1:${s.panelPort}/?k=<面板 key>",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "当前 key 末四位 ${s.webKey.takeLast(4)} · 重置后会自动重启网关",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(
                        onClick = {
                            copyTo(ctx, "http://127.0.0.1:${s.panelPort}/?k=${s.webKey}")
                            scope.launch { snackbar.showSnackbar("已复制带 key 的面板地址") }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("复制面板地址（含 key）", style = MaterialTheme.typography.labelMedium) }
                }
            }

            // ── DSH Go 接入 ──
            item(key = "gatewayKey") {
                GatewayKeySection(vm, s.gatewayKey, s.gatewayPort, snackbar, scope)
            }

            // ── 配置备份 ──
            item(key = "backup") { BackupSection(ctx, snackbar, scope) }

            // ── 版本 ──
            item(key = "version") { VersionSection(vm, snackbar, scope) }

            // ── 网关二进制 ──
            item(key = "gatewayBin") { GatewayUpdateSection(vm, snackbar, scope) }

            // ── 后台保活 ──
            item(key = "keepAlive") { KeepAliveSection(ctx) }
        }
    }
}

/** 统一的分组卡片：图标 + 标题（+ 右侧灰字提示）+ 内容。 */
@Composable
private fun SectionCard(
    icon: ImageVector,
    title: String,
    hint: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(shape = CardShape, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(7.dp))
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
                if (hint != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            content()
        }
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun CompactField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value, onValueChange = onChange,
        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

/** 开关行：左侧标题/说明最多两行省略，开关固定靠右对齐，长文案不会把开关挤歪。 */
@Composable
private fun ToggleRow(label: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(
                hint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun KeyLine(name: String, value: String, onCopy: () -> Unit, onReset: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    mask(value),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onCopy, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.ContentCopy, "复制", Modifier.size(18.dp))
            }
            TextButton(onClick = onReset) { Text("重置", style = MaterialTheme.typography.labelMedium) }
        }
    }
}

/** DSH Go 接入密钥。 */
@Composable
private fun GatewayKeySection(
    vm: SettingsViewModel,
    savedKey: String,
    gatewayPort: Int,
    snackbar: SnackbarHostState,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val ctx = LocalContext.current
    val keys by vm.keys.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()
    val result by vm.testResult.collectAsStateWithLifecycle()
    var input by remember(savedKey) { mutableStateOf(savedKey) }

    SectionCard(icon = Icons.Default.Key, title = "DSH Go 接入") {
        Text(
            "magpie 只认它自己开的密钥：面板 → 网关(Gateway) → 新建密钥，然后回来刷新。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (keys.isNotEmpty()) {
            keys.forEach { k ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                k.name,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                mask(k.secret),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = {
                            copyTo(ctx, k.secret); scope.launch { snackbar.showSnackbar("已复制 ${k.name}") }
                        }, modifier = Modifier.size(34.dp)) { Icon(Icons.Default.ContentCopy, "复制", Modifier.size(16.dp)) }
                        TextButton(onClick = { vm.setGatewayKey(k.secret); input = k.secret }) {
                            Text("使用", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.refreshKeys() }, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) {
                Text("刷新", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(onClick = { vm.useFirstKey(); vm.refreshKeys() }, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) {
                Text("填入第一条", style = MaterialTheme.typography.labelMedium)
            }
        }

        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text("网关密钥", style = MaterialTheme.typography.labelSmall) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    vm.setGatewayKey(input)
                    scope.launch { snackbar.showSnackbar("已保存，重启网关后生效") }
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text("保存", style = MaterialTheme.typography.labelMedium) }
            OutlinedButton(
                onClick = { vm.testKey(input.ifBlank { savedKey }) },
                enabled = !testing,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text(if (testing) "测试中…" else "测试连接", style = MaterialTheme.typography.labelMedium) }
        }
        result?.let { r ->
            Text(
                if (r.ok) "连接正常 · ${r.message}" else "连接失败 · ${r.message}",
                style = MaterialTheme.typography.labelSmall,
                color = if (r.ok) MagpieStatus.success else MaterialTheme.colorScheme.error,
            )
        }
        Text(
            "http://${com.usemagpie.app.core.GatewayKeys.localIPv4() ?: "<手机IP>"}:$gatewayPort/v1",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 版本更新（更新源固定内置）。 */
@Composable
private fun VersionSection(
    vm: SettingsViewModel,
    snackbar: SnackbarHostState,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val update by vm.update.collectAsStateWithLifecycle()
    val checking by vm.checking.collectAsStateWithLifecycle()

    SectionCard(icon = Icons.Default.SystemUpdate, title = "版本") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "v${vm.installedName} (${vm.installedCode})",
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            val u = update
            val (txt, color) = when {
                checking -> "检查中…" to MaterialTheme.colorScheme.onSurfaceVariant
                u == null -> "未检查" to MaterialTheme.colorScheme.onSurfaceVariant
                !u.ok -> "失败" to MaterialTheme.colorScheme.error
                u.hasUpdate -> "有新版本" to MaterialTheme.colorScheme.primary
                else -> "已最新" to MagpieStatus.success
            }
            Text(txt, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
        }
        val u = update
        if (u != null && u.ok && u.hasUpdate) {
            Text(
                "新版本 ${u.feed?.versionName ?: ""}，去首页点「立即更新」",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (u != null && !u.ok) {
            Text(
                "检查失败：${u.error ?: "未知"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        OutlinedButton(
            onClick = { vm.checkNow() },
            enabled = !checking,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (checking) "检查中…" else "检查更新", style = MaterialTheme.typography.labelMedium) }
    }
}

/** 网关二进制单独更新。 */
@Composable
private fun GatewayUpdateSection(
    vm: SettingsViewModel,
    snackbar: SnackbarHostState,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val ctx = LocalContext.current
    val check by vm.gwCheck.collectAsStateWithLifecycle()
    val checking by vm.gwChecking.collectAsStateWithLifecycle()
    val progress by vm.gwProgress.collectAsStateWithLifecycle()
    val error by vm.gwError.collectAsStateWithLifecycle()
    val staged = remember(check) { com.usemagpie.app.core.GatewayUpdater.stagedVersion(ctx) }

    SectionCard(icon = Icons.Default.Memory, title = "网关二进制") {
        Text(
            "只替换 magpie 程序本体，不重装 App。切换后自动重启网关，出问题可回退内置版本。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.fillMaxWidth()) {
            Text(
                "当前 ${check?.current?.ifBlank { "—" } ?: "—"}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val rel = check?.release
            if (rel != null) {
                Text(
                    "最新 ${rel.version}" + if (check?.hasUpdate == true) " · 可更新" else " · 已最新",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (check?.hasUpdate == true) MaterialTheme.colorScheme.primary else MagpieStatus.success,
                )
            }
            if (staged.isNotBlank()) {
                Text(
                    "已下载 $staged",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val p = progress
        if (p != null) {
            LinearProgressIndicator(
                progress = { p.coerceIn(0, 100) / 100f },
                modifier = Modifier.fillMaxWidth().height(5.dp),
            )
            Text("下载中 $p%", style = MaterialTheme.typography.labelSmall)
        }
        error?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { vm.checkGateway() },
                enabled = !checking && p == null,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text(if (checking) "检查中…" else "检查", style = MaterialTheme.typography.labelMedium) }
            Button(
                onClick = { vm.updateGateway(); scope.launch { snackbar.showSnackbar("下载完成后自动重启网关") } },
                enabled = check?.hasUpdate == true && p == null,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text(if (p != null) "下载中…" else "更新", style = MaterialTheme.typography.labelMedium) }
        }
        if (staged.isNotBlank()) {
            TextButton(onClick = {
                vm.revertGateway(); scope.launch { snackbar.showSnackbar("已回到内置网关") }
            }) { Text("回退内置版本", style = MaterialTheme.typography.labelMedium) }
        }
    }
}

/** 后台保活状态。 */
@Composable
private fun KeepAliveSection(ctx: Context) {
    var batteryOk by remember { mutableStateOf(KeepAlive.isIgnoringBattery(ctx)) }
    var overlayOk by remember { mutableStateOf(KeepAlive.canDrawOverlay(ctx)) }

    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                batteryOk = KeepAlive.isIgnoringBattery(ctx)
                overlayOk = KeepAlive.canDrawOverlay(ctx)
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    SectionCard(icon = Icons.Default.Shield, title = "后台保活") {
        StatusLine("电池优化豁免", batteryOk) { KeepAlive.openAppDetails(ctx) }
        StatusLine("常驻悬浮图层", overlayOk) {
            if (overlayOk) KeepAlive.openAppDetails(ctx) else KeepAlive.openOverlaySettings(ctx)
        }
        Text(
            "前台服务 + 10 秒看门狗 + 5 分钟闹钟 + JobScheduler 四层守护。缺任一项后台都可能被冻结。",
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

@Composable
private fun StatusLine(label: String, ok: Boolean, onFix: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(7.dp)
                .background(if (ok) MagpieStatus.success else MagpieStatus.warning, RoundedCornerShape(4.dp)),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            "$label · ${if (ok) "已开启" else "未开启"}",
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!ok) TextButton(onClick = onFix) { Text("去开启", style = MaterialTheme.typography.labelMedium) }
    }
}

/**
 * 「备份」区块：把设置 / 渠道 / 网关密钥导出成一个 JSON，或从备份写回。
 *
 * 两个按钮都用 SAF（CreateDocument / OpenDocument），拿到的是一次性 Uri，不需要任何存储权限。
 * 导入前必须过一次确认框：它会覆盖当前设置并合并渠道配置，而且备份文件里 key 是明文。
 * 导入是同步文件 IO，放 Dispatchers.IO，别卡住设置页的滚动。
 */
@Composable
private fun BackupSection(ctx: Context, snackbar: SnackbarHostState, scope: CoroutineScope) {
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ConfigBackup.MIME),
    ) { uri ->
        if (uri != null) {
            val r = ConfigBackup.exportTo(ctx, uri)
            val msg = r.getOrNull()?.let { ctx.getString(R.string.backup_export_ok, it) }
                ?: ctx.getString(R.string.backup_export_fail, r.exceptionOrNull()?.message ?: "未知错误")
            scope.launch { snackbar.showSnackbar(msg) }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) pendingImport = uri }

    SectionCard(
        icon = Icons.Default.SaveAlt,
        title = stringResource(R.string.backup_title),
        hint = stringResource(R.string.backup_hint),
    ) {
        Text(
            stringResource(R.string.backup_desc),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { exportLauncher.launch(ConfigBackup.suggestedFileName()) },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.backup_export), style = MaterialTheme.typography.labelMedium, maxLines = 1) }
            FilledTonalButton(
                onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.backup_import), style = MaterialTheme.typography.labelMedium, maxLines = 1) }
        }
        Text(
            stringResource(R.string.backup_plaintext_warn),
            style = MaterialTheme.typography.labelSmall,
            color = MagpieStatus.warning,
        )
    }

    val target = pendingImport
    if (target != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) pendingImport = null },
            title = { Text(stringResource(R.string.backup_import_confirm_title)) },
            text = { Text(stringResource(R.string.backup_import_confirm_msg)) },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { ConfigBackup.importFrom(ctx, target) }
                            // 导入只是改了磁盘：网关的渠道表/密钥/面板 key 都是启动时读进内存的，
                            // 网关在跑就必须让它按新配置重启，否则下一次面板保存会把导入的配置写回去。
                            val restarted = r.ok && ConfigBackup.restartGatewayIfRunning(ctx)
                            busy = false
                            pendingImport = null
                            snackbar.showSnackbar(
                                when {
                                    !r.ok -> importFailText(ctx, r)
                                    restarted -> ctx.getString(R.string.backup_import_ok_restarted, r.summary())
                                    else -> ctx.getString(R.string.backup_import_ok, r.summary())
                                },
                            )
                        }
                    },
                ) {
                    Text(
                        if (busy) stringResource(R.string.backup_import_busy)
                        else stringResource(R.string.backup_import_confirm_ok),
                    )
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { pendingImport = null }) {
                    Text(stringResource(R.string.backup_cancel))
                }
            },
        )
    }
}

/** 导入失败的三种文案：schema 不支持 / 解析失败 / 读写失败。 */
private fun importFailText(ctx: Context, r: ConfigBackup.ImportResult): String =
    when (r.fail) {
        ConfigBackup.Fail.UNSUPPORTED -> ctx.getString(R.string.backup_import_schema, r.message)
        ConfigBackup.Fail.PARSE -> ctx.getString(R.string.backup_import_parse, r.message)
        else -> ctx.getString(R.string.backup_import_io, r.message)
    }

// ── 工具 ──

private fun mask(k: String): String = when {
    k.isBlank() -> "—"
    k.length <= 8 -> "•".repeat(k.length)
    k.length <= 20 -> k.take(4) + "•".repeat(k.length - 8) + k.takeLast(4)
    else -> k.take(11) + "•".repeat(16) + k.takeLast(4)
}

private fun copyTo(ctx: Context, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("key", text))
}
