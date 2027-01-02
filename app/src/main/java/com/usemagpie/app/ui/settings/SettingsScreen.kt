package com.usemagpie.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.usemagpie.app.MainActivity
import com.usemagpie.app.BuildConfig
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.GatewayService
import com.usemagpie.app.core.Settings
import com.usemagpie.app.ui.theme.UiPrefs
import kotlinx.coroutines.launch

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

    // 搜索：只渲染标题 / hint / 关键词命中关键词的分组。
    // remember(q) 缓存过滤结果，输入时只重算一次，不在每帧里扫字符串。
    var query by remember { mutableStateOf("") }
    val q = query.trim()
    val visibleKeys: Set<String>? = remember(q) {
        if (q.isBlank()) null else SETTINGS_GROUPS.filter { it.matches(q) }.map { it.key }.toSet()
    }
    fun shown(key: String): Boolean = visibleKeys == null || key in visibleKeys

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title), fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back))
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

            // ── 搜索 ──
            item(key = "search") { SearchField(query) { query = it } }
            if (visibleKeys != null && visibleKeys.isEmpty()) {
                item(key = "searchEmpty") { NoMatchHint(q) }
            }

            // ── 恢复默认：常用开关/限额一键还原，省得逐项往回改 ──
            if (shown("restoreDefaults")) item(key = "restoreDefaults") {
                SectionCard(icon = Icons.Default.Refresh, title = "恢复默认设置") {
                    Text(
                        "把「开机自启 / 局域网 / 每日限额 / 额度预警」恢复默认（其它设置不变）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(
                        onClick = {
                            vm.setAutoStart(true)
                            vm.setAllowLan(false)
                            vm.setDailyReqLimit(0)
                            vm.setDailyFailLimit(0)
                            Settings.get(ctx).setQuotaAlertOn(true)
                            Settings.get(ctx).setQuotaAlertPct(10)
                            dailyReqLimit = "0"
                            dailyFailLimit = "0"
                            scope.launch { snackbar.showSnackbar("已恢复默认设置") }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("恢复默认") }
                }
            }

            // ── 端口 ──
            if (shown("ports")) item(key = "ports") {
                SectionCard(icon = Icons.Default.SettingsEthernet, title = stringResource(R.string.settings_section_ports), hint = stringResource(R.string.settings_ports_hint)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CompactField(
                            value = panelPort,
                            onChange = { panelPort = it.filter { c -> c.isDigit() } },
                            label = stringResource(R.string.settings_label_panel), modifier = Modifier.weight(1f),
                        )
                        CompactField(
                            value = gwPort,
                            onChange = { gwPort = it.filter { c -> c.isDigit() } },
                            label = stringResource(R.string.settings_label_gateway), modifier = Modifier.weight(1f),
                        )
                    }
                    Button(
                        onClick = {
                            val pp = panelPort.toIntOrNull()
                            val gp = gwPort.toIntOrNull()
                            if (pp != null && gp != null && pp in 1024..65535 && gp in 1024..65535 && pp != gp) {
                                vm.setPanelPort(pp); vm.setGatewayPort(gp)
                                GatewayService.start(ctx)
                                scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_port_saved)) }
                            } else {
                                scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_port_invalid)) }
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) { Text(stringResource(R.string.settings_save_restart_gateway)) }
                }
            }

            // ── 运行 ──
            if (shown("run")) item(key = "run") {
                SectionCard(icon = Icons.Default.PlayCircleOutline, title = stringResource(R.string.settings_section_run)) {
                    ToggleRow(stringResource(R.string.settings_auto_start), stringResource(R.string.settings_auto_start_hint), s.autoStart) { vm.setAutoStart(it) }
                    RowDivider()
                    ToggleRow(
                        stringResource(R.string.settings_allow_lan), stringResource(R.string.settings_allow_lan_hint, s.panelPort),
                        s.allowLan,
                    ) { vm.setAllowLan(it) }
                    RowDivider()
                    Text(stringResource(R.string.settings_limit_title), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CompactField(
                            value = dailyReqLimit,
                            onChange = { dailyReqLimit = it.filter { c -> c.isDigit() } },
                            label = stringResource(R.string.settings_daily_req_limit), modifier = Modifier.weight(1f),
                        )
                        CompactField(
                            value = dailyFailLimit,
                            onChange = { dailyFailLimit = it.filter { c -> c.isDigit() } },
                            label = stringResource(R.string.settings_daily_fail_limit), modifier = Modifier.weight(1f),
                        )
                    }
                    Button(
                        onClick = {
                            val rl = dailyReqLimit.toIntOrNull() ?: 0
                            val fl = dailyFailLimit.toIntOrNull() ?: 0
                            if (rl in 0..1_000_000 && fl in 0..1_000_000) {
                                vm.setDailyReqLimit(rl); vm.setDailyFailLimit(fl)
                                scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_limits_saved)) }
                            } else {
                                scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_limits_invalid)) }
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) { Text(stringResource(R.string.settings_save_limits)) }

                }
            }

            // ── 额度预警（P2：账号剩余额度低于阈值时发通知）──
            if (shown("quotaAlert")) item(key = "quotaAlert") { QuotaAlertSettings() }

            // ── 外观 ──
            if (shown("appearance")) item(key = "appearance") {
                SectionCard(icon = Icons.Default.Palette, title = stringResource(R.string.settings_section_appearance)) {
                    ToggleRow(
                        stringResource(R.string.settings_dynamic_color),
                        stringResource(R.string.settings_dynamic_color_hint),
                        dynamicColor,
                    ) { UiPrefs.setDynamicColor(ctx, it) }
                }
            }

            // ── 访问密钥 ──
            if (shown("webKey")) item(key = "webKey") {
                SectionCard(icon = Icons.Default.VpnKey, title = stringResource(R.string.settings_section_web_key)) {
                    KeyLine(
                        name = stringResource(R.string.settings_panel_key),
                        value = s.webKey,
                        onCopy = { copyTo(ctx, s.webKey); scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_panel_key_copied)) } },
                        onReset = {
                            val k = vm.regenWeb(); copyTo(ctx, k)
                            scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_panel_key_reset)) }
                        },
                    )
                    Text(
                        stringResource(R.string.settings_panel_addr, s.panelPort),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stringResource(R.string.settings_key_last4, s.webKey.takeLast(4)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(
                        onClick = {
                            copyTo(ctx, "http://127.0.0.1:${s.panelPort}/?k=${s.webKey}")
                            scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_panel_addr_copied)) }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.settings_copy_panel_addr), style = MaterialTheme.typography.labelMedium) }
                }
            }

            // ── Agent 接入 ──
            if (shown("gatewayKey")) item(key = "gatewayKey") {
                GatewayKeySection(vm, s.gatewayKey, s.gatewayPort, snackbar, scope)
            }

            // ── 配置备份 ──
            if (shown("backup")) item(key = "backup") { BackupSection(ctx, snackbar, scope) }

            // ── 版本 ──
            if (shown("version")) item(key = "version") { VersionSection(vm, snackbar, scope) }

            // ── 网关二进制 ──
            if (shown("gatewayBin")) item(key = "gatewayBin") { GatewayUpdateSection(vm, snackbar, scope) }

            // ── 网关版本（只读展示：运行中/内置）──
            if (shown("gatewayVer")) item(key = "gatewayVer") { GatewayVersionSection(vm) }

            // ── 后台保活 ──
            if (shown("keepAlive")) item(key = "keepAlive") { KeepAliveSection(ctx) }

            // ── 保活体检（4 项权限集中一处，缺哪项点哪项） ──
            if (shown("keepHealth")) item(key = "keepHealth") { KeepHealthSection(ctx) }

            // ── 诊断（崩溃现场） ──
            if (shown("diagnostics")) item(key = "diagnostics") {
                SectionCard(icon = Icons.Default.Warning, title = stringResource(R.string.settings_section_diagnostics)) {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { nav.navigate(MainActivity.ROUTE_DIAGNOSTICS) }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_crash_records), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                stringResource(R.string.settings_crash_records_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text("›", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/**
 * 设置页分组的可搜索元数据。
 *
 * [hint] 是卡片右上角那句灰字（分组本身没写灰字的，这里是概括文案，只用于搜索），
 * [keywords] 只用于搜索：很多分组标题很短，用户想搜「限额」「局域网」「加密」时得靠关键词命中。
 */
internal data class SettingsGroup(
    val key: String,
    val title: String,
    val hint: String,
    val keywords: String,
) {
    fun matches(q: String): Boolean =
        title.contains(q, ignoreCase = true) ||
            hint.contains(q, ignoreCase = true) ||
            keywords.contains(q, ignoreCase = true)
}

private val SETTINGS_GROUPS = listOf(
    SettingsGroup("ports", "端口", "改完需重启网关生效", "port 端口 端口号 面板 网关"),
    SettingsGroup("run", "运行", "开机自启 / 局域网 / 限额", "自启 开机 局域网 lan 限额 上限 请求 失败"),
    SettingsGroup("appearance", "外观", "动态取色", "外观 主题 颜色 取色 动态 壁纸"),
    SettingsGroup("webKey", "访问密钥", "面板 key", "key 密钥 面板 地址 复制 重置"),
    SettingsGroup("gatewayKey", "Agent 接入", "网关密钥", "dsh go claude code codex cursor cline chatbox 网关 密钥 连接 测试"),
    SettingsGroup("backup", "配置备份", "导出 / 导入 / 加密", "备份 导出 导入 加密 密码 json"),
    SettingsGroup("version", "版本", "检查更新", "版本 更新 app 升级"),
    SettingsGroup("gatewayBin", "网关二进制", "单独更新 / 回退", "网关 二进制 更新 回退 下载"),
    SettingsGroup("gatewayVer", "网关版本", "运行中 / 内置（只读）", "网关 版本 version 运行中 内置"),
    SettingsGroup("keepAlive", "后台保活", "自启动白名单", "保活 后台 自启动 白名单 应用详情 守护"),
    SettingsGroup("keepHealth", "保活体检", "悬浮图层 / 电池 / 闹钟 / 通知", "体检 权限 悬浮 图层 电池 优化 精确 闹钟 通知"),
    SettingsGroup("quotaAlert", "额度预警", "账号剩余额度 / 通知阈值", "额度 余额 预警 通知 阈值 剩余 quota 账号"),
    SettingsGroup("restoreDefaults", "恢复默认", "一键还原常用设置", "恢复 默认 重置 reset 还原"),
    SettingsGroup("diagnostics", "诊断", "崩溃记录 / 导出", "诊断 崩溃 闪退 crash 记录 导出"),
)

/** 设置页顶部搜索框：单行 + 放大镜 + 有内容时给清空按钮。 */
@Composable
internal fun SearchField(query: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        singleLine = true,
        placeholder = {
            Text(
                stringResource(R.string.settings_search_placeholder),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        },
        leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(18.dp)) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onChange("") }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Default.Clear, stringResource(R.string.settings_clear), Modifier.size(18.dp))
                }
            }
        },
        textStyle = MaterialTheme.typography.bodyMedium,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun NoMatchHint(q: String) {
    Card(shape = CardShape, modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Default.Search, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.settings_no_match), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.settings_no_match_hint, q),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * 网关版本（只读）：显示当前**运行中**的网关版本；读不到时回退展示**内置**版本。
 * 纯展示，不改任何设置；右侧小刷新按钮仅重查一次版本号（IO 线程）。
 */
@Composable
internal fun GatewayVersionSection(vm: SettingsViewModel) {
    val running by vm.gwVersion.collectAsStateWithLifecycle()
    val builtin = BuildConfig.GATEWAY_VERSION
    SectionCard(icon = Icons.Default.Memory, title = stringResource(R.string.settings_gw_version_card)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val label = if (!running.isNullOrBlank()) stringResource(R.string.settings_gw_version_running, running!!) else stringResource(R.string.settings_gw_version_builtin, builtin)
            Text(
                stringResource(R.string.settings_gw_version_label, label),
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { vm.refreshGatewayVersion() }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Refresh, stringResource(R.string.settings_gw_version_refresh), Modifier.size(16.dp))
            }
        }
        Text(
            if (!running.isNullOrBlank()) stringResource(R.string.settings_gw_version_detail_running, running!!, builtin) else stringResource(R.string.settings_gw_version_detail_builtin, builtin),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
