package com.usemagpie.app.ui.panel

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavController
import androidx.compose.ui.res.stringResource
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.PanelApi
import com.usemagpie.app.ui.theme.MagpieCard
import com.usemagpie.app.core.RequestStats
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val CardShape = RoundedCornerShape(18.dp)

/**
 * 面板原生概览页 ——「面板真原生化」阶段 1。
 *
 * 数据来自 PanelApi（GET /api/state?k=），不走 WebView。
 * 现在只展示概览：服务模型数、agent 列表（已接入徽章 + 模型数）、提示行。
 * 完整功能（密钥/路由/设置修改）仍在 WebView 版面板，从这里一键可达。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PanelOverviewScreen(nav: NavController) {
    var state by remember { mutableStateOf<PanelApi.State?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    /** 正在执行操作的 agent id（行上转圈，防连点）。 */
    var busyAgent by remember { mutableStateOf<String?>(null) }
    /** 今日用量 + 最近请求 + 活跃请求方（各自独立刷新，互不阻塞）。 */
    var today by remember { mutableStateOf<RequestStats.Snapshot?>(null) }
    var recent by remember { mutableStateOf<List<PanelApi.RecentReq>?>(null) }
    var active by remember { mutableStateOf<List<PanelApi.ActiveClient>?>(null) }
    val scope = rememberCoroutineScope()
    // 页面生命周期：用于「可见才轮询」（见下方 LaunchedEffect）
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 复用同一个 RequestStats 实例：它内部记着已读到的 offset（增量读）。
    // 原先每次 30s 都 new 一个 RequestStats → offset 归零，每轮从文件尾部重读+重解析。
    val stats = remember { RequestStats(nav.context) }

    suspend fun load() {
        loading = true
        error = null
        PanelApi.fetchState(nav.context)
            .onSuccess { state = it }
            .onFailure { error = it.message ?: it.javaClass.simpleName }
        loading = false
    }

    suspend fun loadLocal() {
        // 三个都是文件级读取，串行足够快（增量 + tail）
        today = runCatching { stats.read() }.getOrNull()
        recent = PanelApi.recentRequests(nav.context)
        active = PanelApi.activeClients(nav.context)
    }

    LaunchedEffect(Unit) {
        // 生命周期感知：只在页面处于 STARTED（前台可见）时轮询。
        // 切后台时 repeatOnLifecycle 会取消这个块 → 停掉 30s 定时与文件读取，省电省流量；
        // 回到前台会重新执行整段 = 立刻刷新一次（正确行为）。
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            load()
            loadLocal()
            // 页面可见时 30s 轻刷新一次（与看门狗同节奏，不额外加压）
            while (isActive) {
                delay(30_000)
                // 只有数据真的变了才写 state，避免每次定时刷新都触发一次整页重组。
                // （State/RecentReq/ActiveClient/Snapshot 都是 data class，可用等值比较）
                PanelApi.fetchState(nav.context).onSuccess { fresh -> if (fresh != state) state = fresh }
                runCatching { stats.read() }.getOrNull()?.let { t ->
                    if (t != today) today = t
                }
                val r = PanelApi.recentRequests(nav.context)
                if (r != recent) recent = r
                val ac = PanelApi.activeClients(nav.context)
                if (ac != active) active = ac
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.panel_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        // 不显示网关地址（127.0.0.1:3425 那种一看就是网址），给 App 化的副行
                        Text(
                            when {
                                error != null -> stringResource(R.string.panel_read_failed)
                                loading && state == null -> stringResource(R.string.panel_sub_connecting)
                                state?.fetching == true -> stringResource(R.string.panel_sub_refreshing)
                                state?.last == true -> stringResource(R.string.panel_sub_cached)
                                else -> stringResource(R.string.panel_sub_local_running)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.panel_cd_back))
                    }
                },
                actions = {
                    IconButton(onClick = { scope.launch { load(); loadLocal() } }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.panel_cd_refresh))
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (loading && state == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.height(10.dp))
                        Text(stringResource(R.string.panel_loading_status), style = MaterialTheme.typography.bodySmall)
                    }
                }
                return@Column
            }

            error?.let { msg ->
                ErrorCard(msg, onRetry = { scope.launch { load() } }, onOpenWeb = { nav.navigate("panel") })
                return@Column
            }

            val s = state ?: return@Column
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "summary") { SummaryCard(s, active) }
                item(key = "today") { TodayCard(today) }
                s.notice?.takeIf { it.isNotBlank() }?.let { n ->
                    item(key = "notice") { NoticeCard(n) }
                }
                // 手机上没有桌面 CLI，agents 通常为空——空的时候整块不渲染，别留个「(0)」标题占位
                if (s.agents.isNotEmpty()) {
                    item(key = "agentsTitle") {
                        Text(
                            stringResource(R.string.panel_agents_title, s.agents.size),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    items(s.agents, key = { it.id.ifBlank { it.name } }) { a ->
                        AgentRow(
                            a,
                            busy = busyAgent == a.id,
                            onAction = { act ->
                                scope.launch {
                                    busyAgent = a.id
                                    PanelApi.agentAction(nav.context, act, a.id)
                                        .onSuccess { state = it }
                                        .onFailure { error = it.message ?: it.javaClass.simpleName }
                                    busyAgent = null
                                }
                            },
                        )
                    }
                }
                // 活跃请求方：只看最近真在用的客户端（随使用变化），
                // 不用 state.clients 那 118 个历史名单——那是「认识过谁」，不是「谁在用」
                item(key = "activeTitle") {
                    Text(
                        stringResource(R.string.panel_active_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                item(key = "active") { ActiveClientsCard(active) }
                item(key = "recentTitle") {
                    Text(
                        stringResource(R.string.panel_recent_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                item(key = "recent") { RecentCard(recent) }
                // 原生功能页入口：第一排是本次新增的三个数据页（额度/预测/对比），
                // 第二排是已有的密钥/供应商与 WebView 完整面板。
                item(key = "openData") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { nav.navigate("panelAccounts") },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text(stringResource(R.string.panel_btn_quota), maxLines = 1) }
                        OutlinedButton(
                            onClick = { nav.navigate("panelForecast") },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text(stringResource(R.string.panel_btn_forecast), maxLines = 1) }
                        OutlinedButton(
                            onClick = { nav.navigate("compare") },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text(stringResource(R.string.panel_btn_compare), maxLines = 1) }
                    }
                }
                item(key = "openWeb") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { nav.navigate("panelKeys") },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text(stringResource(R.string.panel_btn_keys), maxLines = 1) }
                        OutlinedButton(
                            onClick = { nav.navigate("panelProviders") },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text(stringResource(R.string.panel_btn_providers), maxLines = 1) }
                        OutlinedButton(
                            onClick = { nav.navigate("panel") },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text(stringResource(R.string.panel_btn_all_features), maxLines = 1) }
                    }
                }
                item(key = "footerSpace") { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
}

@Composable
private fun SummaryCard(s: PanelApi.State, active: List<PanelApi.ActiveClient>?) {
    MagpieCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            SummaryCell(stringResource(R.string.panel_summary_served), s.served.toString(), Modifier.weight(1f))
            SummaryCell("Agent", s.agents.size.toString(), Modifier.weight(1f))
            // 不用 state.clients.size（118 是「历史认识过的所有 client」，会误导）；
            // 这里给最近真在用的活跃客户端数量。
            SummaryCell(stringResource(R.string.panel_summary_active_clients), active?.size?.toString() ?: "—", Modifier.weight(1f))
        }
    }
}

/** 今日用量卡：与通知栏同一份增量统计（RequestStats），失败率高/有错误时高亮。 */
@Composable
private fun TodayCard(snap: RequestStats.Snapshot?) {
    MagpieCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.panel_today_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                if (snap == null) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                } else if (snap.req == 0L) {
                    Text(
                        stringResource(R.string.panel_today_no_req),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (snap != null && snap.req > 0L) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    MiniCell(stringResource(R.string.panel_today_req), snap.req.toString(), Modifier.weight(1f))
                    MiniCell(
                        stringResource(R.string.panel_today_fail),
                        snap.fail.toString(),
                        Modifier.weight(1f),
                        danger = snap.fail > 0L,
                    )
                    MiniCell(stringResource(R.string.panel_today_in), RequestStats.fmtTok(snap.inTok), Modifier.weight(1f))
                    MiniCell(stringResource(R.string.panel_today_out), RequestStats.fmtTok(snap.outTok), Modifier.weight(1f))
                }
                // 模型 TOP3：一眼看出今天的流量构成（拼接字符串只在 snap 变化时重算）
                val top = snap.topModels
                if (top.isNotEmpty()) {
                    val topText = remember(snap) { top.joinToString(" · ") { "${it.model} ${it.req}" } }
                    Text(
                        topText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // 有失败时给最近错误（模型/状态码），红色提醒
                if (snap.fail > 0L) {
                    val rate = String.format(java.util.Locale.US, "%.1f", snap.fail * 100.0 / snap.req)
                    snap.lastError?.let { err ->
                        Text(
                            stringResource(R.string.panel_today_last_error, err.model, err.status, rate),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } ?: Text(
                        stringResource(R.string.panel_today_fail_rate, rate),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

/** 最近请求卡：usage.jsonl 尾部，新→旧，失败行红状态码。 */
@Composable
private fun RecentCard(list: List<PanelApi.RecentReq>?) {
    // 默认只露 4 条：最近请求是最长的卡，整屏被它占满就没法看别的了。
    var expanded by remember { mutableStateOf(false) }
    val all = remember(list) { list.orEmpty() }
    // 展开/折叠切片只在 list 或 expanded 变化时重算，避免无关重组重复切列表
    val shown = remember(all, expanded) { if (expanded) all else all.take(4) }
    MagpieCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            when {
                list == null -> Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                ) { CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp) }
                all.isEmpty() -> Text(
                    stringResource(R.string.panel_recent_empty),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                else -> {
                    shown.forEachIndexed { i, r ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    r.model.ifBlank { "?" },
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val time = remember(r.t) { shortTime(r.t) }
                                time?.let {
                                    Text(
                                        it,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                RequestStats.fmtMs(r.ms),
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                r.status.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = if (r.status in 200..299) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.error,
                            )
                        }
                        if (i != shown.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        }
                    }
                    // 折叠/展开：超过 4 条才给按钮
                    if (all.size > 4) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        TextButton(
                            onClick = { expanded = !expanded },
                            modifier = Modifier.fillMaxWidth().height(34.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                        ) {
                            Text(
                                if (expanded) stringResource(R.string.panel_recent_collapse) else stringResource(R.string.panel_recent_expand_all, all.size),
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Icon(
                                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                null,
                                Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** ISO 时间串 → 当天 HH:mm:ss（跨天带 MM-dd）；解析失败返回 null，不显示。 */
private fun shortTime(raw: String): String? = runCatching {
    val instant = java.time.Instant.parse(raw)
    val now = java.time.LocalDate.now()
    val d = instant.atZone(java.time.ZoneId.systemDefault())
    val base = d.toLocalTime().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()
    if (d.toLocalDate() == now) base else d.toLocalDate().toString().substring(5) + " " + base
}.getOrNull()

@Composable
private fun MiniCell(label: String, value: String, mod: Modifier, danger: Boolean = false) {
    Column(mod, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** 活跃请求方：谁真的在用这个网关（来自最近请求聚合，随使用变化）。 */
@Composable
private fun ActiveClientsCard(list: List<PanelApi.ActiveClient>?) {
    MagpieCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            when {
                list == null -> Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                ) { CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp) }
                list.isEmpty() -> Text(
                    stringResource(R.string.panel_active_empty),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                else -> list.forEachIndexed { i, c ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            c.name,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.panel_active_count, c.count),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            agoText(c.lastAtMs),
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(52.dp),
                        )
                    }
                    if (i != list.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                }
            }
        }
    }
}

/** 距今多久：刚刚 / N分前 / N小时前 / N天前。 */
private fun agoText(atMs: Long): String {
    if (atMs <= 0L) return "—"
    val diff = System.currentTimeMillis() - atMs
    if (diff < 60_000L) return AppStrings.g(R.string.panel_ago_just_now)
    val min = diff / 60_000L
    if (min < 60) return AppStrings.g(R.string.panel_ago_minutes, min)
    val h = min / 60
    if (h < 24) return AppStrings.g(R.string.panel_ago_hours, h)
    return AppStrings.g(R.string.panel_ago_days, h / 24)
}

@Composable
private fun SummaryCell(label: String, value: String, mod: Modifier) {
    Column(mod, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun NoticeCard(text: String) {
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

@Composable
private fun AgentRow(a: PanelApi.Agent, busy: Boolean, onAction: (String) -> Unit) {
    val clipboard = LocalClipboardManager.current
    var menuOpen by remember { mutableStateOf(false) }
    MagpieCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        a.name.ifBlank { a.id },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (a.wired) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                stringResource(R.string.panel_agent_wired),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                val cliMissingText = stringResource(R.string.panel_agent_cli_missing)
                val notWiredText = a.source?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.panel_agent_not_wired, it) }
                val staleText = if (a.stale > 0) stringResource(R.string.panel_agent_stale, a.stale) else null
                val modelsText = stringResource(R.string.panel_agent_models, a.models?.shown ?: 0)
                val parts = mutableListOf<String>()
                if (a.cliMissing) parts.add(cliMissingText) else notWiredText?.let { parts.add(it) }
                staleText?.let { parts.add(it) }
                if (parts.isEmpty()) parts.add(modelsText)
                val sub = parts.joinToString(" · ")
                Text(
                    sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Box {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.panel_cd_actions), modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (a.wired) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.panel_agent_disconnect)) },
                                onClick = { menuOpen = false; onAction("disconnect") },
                            )
                        } else if (!a.cliMissing) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.panel_agent_connect)) },
                                onClick = { menuOpen = false; onAction("connect") },
                            )
                        }
                        a.command?.takeIf { it.isNotBlank() }?.let { cmd ->
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.panel_agent_copy_cmd)) },
                                onClick = {
                                    menuOpen = false
                                    clipboard.setText(AnnotatedString(cmd))
                                },
                            )
                        }
                        if (a.stale > 0) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.panel_agent_reapply)) },
                                onClick = { menuOpen = false; onAction("reapply") },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            Text(
                stringResource(R.string.panel_agent_model_count, a.models?.shown ?: 0),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ErrorCard(msg: String, onRetry: () -> Unit, onOpenWeb: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Default.ErrorOutline, null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(30.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.panel_error_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            msg,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpenWeb) { Text(stringResource(R.string.panel_error_open_web)) }
            Button(onClick = onRetry) { Text(stringResource(R.string.panel_retry)) }
        }
    }
}
