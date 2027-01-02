package com.usemagpie.app.ui.panel

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.compose.ui.res.stringResource
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.QuotaApi
import com.usemagpie.app.core.QuotaHistory
import com.usemagpie.app.core.Settings
import com.usemagpie.app.ui.theme.MagpieCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 账号余额 / 额度原生页 ——「面板真原生化」阶段 5（只读）。
 *
 * GET /api/usage/quotas 拉各供应商账号的额度：滚动窗口用量、绝对计数、
 * 钱包余额、读取失败的账号。数据与完整面板同一份，只读，不改任何东西。
 *
 * 语义要点（见 QuotaApi / quotas.go）：
 *  - windows[].used / remaining 是百分比(0-100)，用来画进度条；
 *  - amount / limit / unit 是绝对数（如 410.54/780 积分），显示在窗口下方小字；
 *  - error 非空 = 这条账号读失败（如 429 限流），整卡标红并显示原文；
 *  - 排序：error 卡排最前，其余按「最紧张窗口 remaining 最小」升序。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PanelAccountsScreen(nav: NavController) {
    var quotas by remember { mutableStateOf<List<QuotaApi.Quota>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var noEndpoint by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(Instant.now()) }
    // 0=全部 1=快用完 2=有错误；跨配置变化/重组后仍记住选择
    var filter by rememberSaveable { mutableStateOf(0) }
    /** provider|user -> 近 7 天剩余百分比序列（额度历史，可能为空） */
    var trends by remember { mutableStateOf<Map<String, List<Pair<String, Double>>>>(emptyMap()) }
    /** 轻量包提示条是否已被用户关掉 */
    var lightHintDismissed by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val ctx = LocalContext.current
    // 「快用完」阈值与 QuotaWatcher 对齐：读 Settings.quotaAlertPct（默认 10），改设置后即时刷新
    val settings = remember { Settings.get(ctx) }
    val settingsSnap by settings.state.collectAsState()
    val alertPct = settingsSnap.quotaAlertPct

    // CSV 导出：用户选位置后写 UTF-8 BOM + CSV（与用量页同一套 CreateDocument 写法）
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            // 构建 CSV + 写盘都放 IO 线程，避免大数据集卡主线程
            val result = withContext(Dispatchers.IO) {
                val (text, rows) = buildQuotaCsv(quotas.orEmpty())
                val ok = runCatching {
                    ctx.contentResolver.openOutputStream(uri, "wt")?.use {
                        it.write(text.toByteArray(Charsets.UTF_8))
                    } != null
                }.getOrDefault(false)
                ok to rows
            }
            val (ok, rows) = result
            Toast.makeText(ctx, if (ok) AppStrings.g(R.string.panel_accounts_toast_exported, rows) else AppStrings.g(R.string.panel_accounts_toast_export_failed), Toast.LENGTH_SHORT).show()
        }
    }

    suspend fun load(asked: Boolean) {
        if (asked) refreshing = true else if (quotas == null) loading = true
        QuotaApi.fetch(nav.context, asked)
            .onSuccess {
                quotas = it
                now = Instant.now()
                error = null
                noEndpoint = false
                // 额度历史趋势：一次读全文件并按账号分好组（别按账号各读一遍，O(账号数) 次全量读）
                trends = withContext(Dispatchers.IO) { QuotaHistory.seriesAll(nav.context) }
                // 刷新成功给一句反馈（否则手动刷新完用户不知道有没有生效）
                if (asked) scope.launch { snackbar.showSnackbar("已刷新 · ${it.size} 个账号") }
            }
            .onFailure { e ->
                when {
                    e is QuotaApi.QuotaUnavailable -> {
                        if (quotas == null) {
                            quotas = emptyList()
                            noEndpoint = true
                        }
                    }
                    quotas == null -> error = e.message ?: e.javaClass.simpleName
                    asked -> snackbar.showSnackbar(AppStrings.g(R.string.panel_accounts_toast_refresh_failed, e.message ?: AppStrings.g(R.string.panel_unknown_error)))
                }
            }
        if (asked) refreshing = false else loading = false
    }

    // 首次进入：先读缓存快出，再自动 asked=true 重读一次
    LaunchedEffect(Unit) {
        load(asked = false)
        load(asked = true)
    }

    val total = quotas?.size ?: 0
    val counts = countsOf(quotas.orEmpty(), alertPct)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.panel_accounts_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(
                            countsLine(total, counts),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.panel_cd_back))
                    }
                },
                actions = {
                    IconButton(
                        onClick = { exportLauncher.launch(quotaCsvName()) },
                        enabled = quotas?.isNotEmpty() == true,
                    ) {
                        Icon(Icons.Default.FileDownload, stringResource(R.string.panel_accounts_export_cd))
                    }
                    IconButton(onClick = { scope.launch { load(asked = true) } }, enabled = !refreshing && !loading) {
                        if (refreshing) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Refresh, stringResource(R.string.panel_cd_refresh))
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            when {
                loading && quotas == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.height(10.dp))
                        Text(stringResource(R.string.panel_accounts_loading), style = MaterialTheme.typography.bodySmall)
                    }
                }
                error != null && quotas == null -> ErrorState(error ?: "") {
                    scope.launch {
                        load(asked = false)
                        load(asked = true)
                    }
                }
                else -> {
                    val list = quotas.orEmpty()
                    when {
                        noEndpoint -> EmptyState(
                            stringResource(R.string.panel_accounts_no_endpoint_title),
                            stringResource(R.string.panel_accounts_no_endpoint_desc),
                            actionLabel = "重试",
                            onAction = { scope.launch { load(asked = true) } },
                        )
                        list.isEmpty() -> EmptyState(
                            stringResource(R.string.panel_accounts_empty_title),
                            stringResource(R.string.panel_accounts_empty_desc),
                            actionLabel = "重试",
                            onAction = { scope.launch { load(asked = true) } },
                        )
                        else -> {
                            // 渲染项：一个 provider 的若干 key（合并成一张卡）/ 若干「同文案读取失败」聚合卡
                            data class Row(
                                /** 同一 provider 下的若干 key；>=2 时合并成一张「账号卡」。 */
                                val keys: List<QuotaApi.Quota> = emptyList(),
                                val errorText: String = "",
                                val names: List<String> = emptyList(),
                            )
                            val rows = remember(list, filter, alertPct) {
                                val base = when (filter) {
                                    1 -> list.filter {
                                        !isRealError(it) &&
                                            (accountSignal(it, alertPct) == Signal.WARN || accountSignal(it, alertPct) == Signal.BAD)
                                    }
                                    // 「有错误」只看真正读失败的；Bun 加载中不算
                                    2 -> list.filter { isRealError(it) }
                                    else -> list
                                }
                                // 有真实额度数据的排最前，读取失败排最后；
                                // 同组内按「最紧张窗口剩余」升序，临时加载提示也排后面。
                                val sorted = base.sortedWith(
                                    compareBy<QuotaApi.Quota> { rankOf(it, alertPct) }
                                        .thenBy { tightestRemaining(it) },
                                )
                                // 两遍构建，避免「error 聚合行 remove+add」把 provider 行下标挤错位：
                                // rank2 里 transient（走 provider 合并）和 noQuotaInfo（走错误聚合）
                                // 会交错，单遍边删边加会让 byProvider 里的旧下标指到别的行，
                                // 把 workbuddy 的 keys 写进 velunqi 聚合行（丢名字和文案）。
                                val providerRows = ArrayList<Row>()
                                val byProviderIdx = LinkedHashMap<String, Int>() // provider → providerRows 下标
                                val errorRows = LinkedHashMap<String, Row>()    // 文案 key → 聚合行（插入序）
                                sorted.forEach { q ->
                                    if (needsGroupCard(q)) {
                                        val k = errorKey(q.error)
                                        val cur = errorRows[k]
                                        errorRows[k] = if (cur == null) {
                                            // 显示用原文（用户能看懂），只把 key 规范化用于合并
                                            Row(errorText = q.error.trim(), names = listOf(displayName(q)))
                                        } else {
                                            cur.copy(names = cur.names + displayName(q))
                                        }
                                    } else {
                                        val idx = byProviderIdx[q.provider]
                                        if (idx == null) {
                                            byProviderIdx[q.provider] = providerRows.size
                                            providerRows.add(Row(keys = listOf(q)))
                                        } else {
                                            val r = providerRows[idx]
                                            providerRows[idx] = r.copy(keys = r.keys + q)
                                        }
                                    }
                                }
                                val out = ArrayList<Row>(providerRows.size + errorRows.size)
                                out.addAll(providerRows)
                                out.addAll(errorRows.values)
                                out
                            }
                            // 轻量包（无 bun）时明确提示，避免用户以为额度功能坏了
                            if (!lightHintDismissed && !hasBunRuntime(ctx)) {
                                LightPackageHint(ctx) { lightHintDismissed = true }
                            }
                            FilterChipsRow(
                                selected = filter,
                                onSelect = { filter = it },
                                total = total,
                                counts = counts,
                                onReset = { filter = 0 },
                            )
                            if (rows.isEmpty()) {
                                FilterEmpty(Modifier.weight(1f)) { filter = 0 }
                            } else {
                                LazyColumn(
                                    Modifier.weight(1f).fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    items(rows.size) { i ->
                                        val row = rows[i]
                                        when {
                                            row.keys.size == 1 -> AccountCard(
                                                row.keys[0], now, alertPct,
                                                trends[trendKey(row.keys[0])].orEmpty(),
                                            )
                                            row.keys.size > 1 -> ProviderCard(row.keys, now, alertPct, trends)
                                            else -> ErrorGroupCard(row.errorText, row.names, errorLabel(row.errorText))
                                        }
                                    }
                                    item(key = "footer") {
                                        Text(
                                            stringResource(R.string.panel_accounts_footer),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    item(key = "footerSpacer") { Spacer(Modifier.height(8.dp)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ErrorState(message: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(30.dp))
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.panel_accounts_error_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        Button(onClick = onRetry) { Text(stringResource(R.string.panel_retry)) }
    }
}

@Composable
internal fun EmptyState(
    title: String,
    desc: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            desc,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        // 空态也要能动手：给一个可点的下一步（如「重试」）
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilterChipsRow(
    selected: Int,
    onSelect: (Int) -> Unit,
    total: Int = 0,
    counts: Counts? = null,
    onReset: () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val labels = listOf(stringResource(R.string.panel_filter_all), stringResource(R.string.panel_filter_near_limit), stringResource(R.string.panel_filter_error))
        // 把每档数量直接写在 chip 上：不用点进去就知道有多少
        val nums = counts?.let { listOf(total, it.warn, it.failed) }
        labels.forEachIndexed { i, label ->
            FilterChip(
                selected = selected == i,
                onClick = { onSelect(i) },
                label = { Text(if (nums == null) label else "$label ${nums[i]}", maxLines = 1) },
            )
        }
        // 已筛选时给一键「重置」（恢复默认筛选=全部）
        if (selected != 0) {
            TextButton(
                onClick = onReset,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Text("恢复默认", style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun FilterEmpty(modifier: Modifier, onReset: () -> Unit = {}) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            Text(stringResource(R.string.panel_filter_empty_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.panel_filter_empty_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onReset) { Text("查看全部", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
        }
    }
}
