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
            Toast.makeText(ctx, if (ok) "已导出 $rows 行" else "导出失败", Toast.LENGTH_SHORT).show()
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
                    asked -> snackbar.showSnackbar("刷新失败：${e.message ?: "未知错误"}")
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
                        Text("账号额度", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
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
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { exportLauncher.launch(quotaCsvName()) },
                        enabled = quotas?.isNotEmpty() == true,
                    ) {
                        Icon(Icons.Default.FileDownload, "导出 CSV")
                    }
                    IconButton(onClick = { scope.launch { load(asked = true) } }, enabled = !refreshing && !loading) {
                        if (refreshing) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Refresh, "刷新")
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
                        Text("读取账号额度…", style = MaterialTheme.typography.bodySmall)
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
                        noEndpoint -> EmptyState("当前 magpie 版本没有额度接口", "这个版本的 magpie 还没有 /api/usage/quotas 接口，升级后再来看。")
                        list.isEmpty() -> EmptyState("没有可显示的账号额度", "额度来自各供应商账号，需在面板里接入账号后才有。")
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
                            FilterChipsRow(selected = filter, onSelect = { filter = it })
                            if (rows.isEmpty()) {
                                FilterEmpty(Modifier.weight(1f))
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
                                            "数据与完整面板同一份（/api/usage/quotas），只读不改任何东西。",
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
private fun ErrorState(message: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(30.dp))
        Spacer(Modifier.height(10.dp))
        Text("额度读取失败", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        Button(onClick = onRetry) { Text("重试") }
    }
}

@Composable
private fun EmptyState(title: String, desc: String) {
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
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterChipsRow(selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val labels = listOf("全部", "快用完", "有错误")
        labels.forEachIndexed { i, label ->
            FilterChip(
                selected = selected == i,
                onClick = { onSelect(i) },
                label = { Text(label) },
            )
        }
    }
}

@Composable
private fun FilterEmpty(modifier: Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            Text("筛选后为空", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                "点「全部」查看所有账号。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AccountCard(q: QuotaApi.Quota, now: Instant, alertPct: Int, trend: List<Pair<String, Double>> = emptyList()) {
    val isError = isRealError(q)
    val transient = q.error.isNotBlank() && isTransientError(q.error)
    val signal = accountSignal(q, alertPct)
    var expanded by remember { mutableStateOf(false) }
    MagpieCard(Modifier.fillMaxWidth()) {
        Column {
            if (isError) {
                // 真正读失败才画红顶条；插件加载中不标红
                Box(Modifier.fillMaxWidth().height(3.dp).background(MaterialTheme.colorScheme.error))
            }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                // ── 头部：头像 + 名称 + 状态徽章 + plan/kind ──
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape)
                            .background(
                                when {
                                    isError -> MaterialTheme.colorScheme.error
                                    transient -> MaterialTheme.colorScheme.surfaceVariant
                                    else -> MaterialTheme.colorScheme.primaryContainer
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            (q.name.ifBlank { q.provider }).trim().take(1).uppercase().ifBlank { "?" },
                            color = if (isError) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            q.name.ifBlank { q.provider }.ifBlank { "未知账号" },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val account = q.alias.ifBlank { q.user }
                        if (account.isNotBlank()) {
                            Text(
                                maskAccount(account),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        StatusBadge(signal, isError, transient)
                        val right = listOf(q.plan.trim(), kindLabel(q.kind))
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                        if (right.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                right,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                if (isError || transient) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(
                            Icons.Default.ErrorOutline, null,
                            tint = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                q.error,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                // 关键：错误文案默认最多 2 行，不再让长英文段落刷屏
                                maxLines = if (expanded) Int.MAX_VALUE else 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            // 文案较长时才给「展开/收起」
                            if (q.error.length > 90) {
                                TextButton(
                                    onClick = { expanded = !expanded },
                                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                                    modifier = Modifier.height(24.dp),
                                ) {
                                    Text(
                                        if (expanded) "收起" else "展开全部",
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }
                    val readAt = QuotaApi.parseInstant(q.readAt) ?: QuotaApi.parseInstant(q.asOf)
                    if (readAt != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "上次读取 ${absTime(readAt)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    // ── 每个窗口一行 ──
                    q.windows.forEach { w -> WindowRow(w, now, alertPct) }
                    // ── 余额 ──
                    BalanceLines(q)
                    // ── 近 7 天剩余趋势（有历史才画）──
                    TrendLine(trend)
                }
            }
        }
    }
}

@Composable
private fun WindowRow(w: QuotaApi.QuotaSpan, now: Instant, alertPct: Int) {
    Spacer(Modifier.height(8.dp))
    // 钱包余额 / 纯文本 / 未读：没有百分比可画
    val noShare = w.text || w.balance != null || w.notReadSince != null
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                w.name.ifBlank { w.lane.ifBlank { "窗口" } },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 96.dp),
            )
            Spacer(Modifier.width(8.dp))
            when {
                w.unlimited -> Text(
                    "不限量",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                noShare -> Text(
                    walletText(w),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                else -> {
                    ProgressBar(
                        fraction = (w.used / 100.0).toFloat(),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "已用 ${pct(w.used)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (w.remaining <= alertPct.toDouble()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
        // 小字：绝对计数 + display + 重置时间
        val details = ArrayList<String>(3)
        if (!w.unlimited && !noShare) {
            if (w.limit > 0.0) {
                val unit = if (w.unit.isNotBlank()) " ${w.unit}" else ""
                details.add("${fmtNum(w.amount)}/${fmtNum(w.limit)}$unit")
            }
            if (w.display.isNotBlank()) details.add(w.display)
        }
        QuotaApi.parseInstant(w.resetsAt)?.let { details.add(resetText(it, now)) }
        if (details.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                details.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        QuotaApi.parseInstant(w.runsOutAt)?.let {
            Text(
                "额度将耗尽于 ${absTime(it)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 手画进度条（不用 LinearProgressIndicator，避免 M3 版本签名差异）。 */
@Composable
private fun ProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    val f = fraction.coerceIn(0f, 1f)
    Box(
        modifier
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        if (f > 0f) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(f)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

@Composable
private fun StatusBadge(signal: Signal, isError: Boolean, transient: Boolean = false) {
    val text: String
    val container: androidx.compose.ui.graphics.Color
    val content: androidx.compose.ui.graphics.Color
    when {
        isError -> {
            text = "读取失败"
            container = MaterialTheme.colorScheme.errorContainer
            content = MaterialTheme.colorScheme.onErrorContainer
        }
        transient -> {
            text = "加载中"
            container = MaterialTheme.colorScheme.surfaceVariant
            content = MaterialTheme.colorScheme.onSurfaceVariant
        }
        signal == Signal.BAD -> {
            text = "已用完"
            container = MaterialTheme.colorScheme.errorContainer
            content = MaterialTheme.colorScheme.onErrorContainer
        }
        signal == Signal.WARN -> {
            text = "快用完"
            container = MaterialTheme.colorScheme.tertiaryContainer
            content = MaterialTheme.colorScheme.onTertiaryContainer
        }
        else -> {
            text = "正常"
            container = MaterialTheme.colorScheme.secondaryContainer
            content = MaterialTheme.colorScheme.onSecondaryContainer
        }
    }
    Surface(shape = RoundedCornerShape(6.dp), color = container) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = content,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

// ───────── 纯函数工具 ─────────

private enum class Signal { OK, WARN, BAD }

/**
 * 临时性错误：插件运行时还没就绪（如 WorkBuddy 的 "Bun runtime not ready: downloading Bun"）。
 * 这类不是账号真的读失败，只是面板插件还在加载，不该标红、不该计入「读取失败」。
 */
private fun isTransientError(error: String): Boolean {
    if (error.isBlank()) return false
    val e = error.lowercase(Locale.ROOT)
    return e.contains("bun runtime not ready") ||
        e.contains("downloading bun") ||
        e.contains("plugins run once it is done") ||
        // bun 运行时可执行文件问题（轻量包去掉 libmagpiebun.so 后，magpie 从 cache 里
        // fork/exec 会失败）：这是插件运行时不可用，不是账号额度真的读失败。
        (e.contains("fork/exec") && e.contains("bun")) ||
        e.contains("magpie-bun:") ||
        (e.contains("bun/1.") && e.contains("no such file"))
}

/**
 * 「这个 key 本身不限量 / 中转站不返回余额」是配置提示，不是读取失败。
 * 典型：this key has no quota of its own (unlimited), so the relay tells it no balance...
 */
private fun isNoQuotaInfo(lower: String): Boolean =
    lower.contains("no quota of its own") ||
        lower.contains("relay tells it no balance") ||
        lower.contains("has no quota") && lower.contains("unlimited")

/** 聚合卡标题/徽章文案：区分「无余额信息」与「读取失败」。 */
private fun errorLabel(errorText: String): String =
    if (isNoQuotaInfo(errorText.lowercase(Locale.ROOT))) "无余额信息" else "读取失败"

/**
 * 所有「需要以聚合卡展示」的账号：真正读失败 + 无余额信息提示。
 * （插件加载中 transient 单独按普通账号卡灰色展示，不聚合。）
 */
private fun needsGroupCard(q: QuotaApi.Quota): Boolean =
    isRealError(q) || isNoQuotaInfo(q.error.lowercase(Locale.ROOT))

/** 真正的读取失败：error 非空且不是临时加载提示。 */
private fun isRealError(q: QuotaApi.Quota): Boolean =
    q.error.isNotBlank() && !isTransientError(q.error) && !isNoQuotaInfo(q.error.lowercase(Locale.ROOT))

/**
 * 排序分组：数字越小越靠前。
 *  0 = 快用完/已用完（有真实数据，最需要看）
 *  1 = 正常（有真实数据）
 *  2 = 插件加载中（临时提示，无数据但会恢复）
 *  3 = 读取失败（无数据，排最后，不再霸屏）
 */
private fun rankOf(q: QuotaApi.Quota, pct: Int): Int = when {
    isRealError(q) -> 3 // 真正读失败，排最后
    isNoQuotaInfo(q.error.lowercase(Locale.ROOT)) -> 2 // 无余额信息（配置提示），倒数第二
    q.error.isNotBlank() && isTransientError(q.error) -> 2 // 插件加载中
    accountSignal(q, pct) == Signal.WARN || accountSignal(q, pct) == Signal.BAD -> 0
    else -> 1
}

/**
 * 顶部计数：正常 / 紧张 / 失败 / 无信息。
 * 「无信息」= 有 error 但不是真失败（无余额信息、插件加载中）——这些确实拿不到数据，
 * 归进「正常」会误导（用户看到 9 正常，其实 8 个没数据）。
 */
private data class Counts(val ok: Int, val warn: Int, val failed: Int, val info: Int)

private fun countsOf(list: List<QuotaApi.Quota>, pct: Int): Counts {
    var ok = 0; var warn = 0; var failed = 0; var info = 0
    list.forEach { q ->
        when {
            isRealError(q) -> failed++
            q.error.isNotBlank() -> info++ // transient / noQuotaInfo
            accountSignal(q, pct) == Signal.WARN -> warn++
            accountSignal(q, pct) == Signal.BAD -> warn++ // 已用完也算需关注
            else -> ok++
        }
    }
    return Counts(ok, warn, failed, info)
}

/** 顶部副标题：0 的档位不占地方，小屏也不会被截断。 */
private fun countsLine(total: Int, c: Counts): String {
    val parts = ArrayList<String>(5)
    parts.add("$total 账号")
    parts.add("${c.ok} 正常")
    if (c.warn > 0) parts.add("${c.warn} 紧张")
    if (c.failed > 0) parts.add("${c.failed} 失败")
    if (c.info > 0) parts.add("${c.info} 无信息")
    return parts.joinToString(" · ")
}

/**
 * 账号的「最紧张」剩余百分比：只统计与 QuotaWatcher.isLow 相同口径的窗口
 * （排除 unlimited / text / 钱包余额 balance!=null / aside / credits），取最小 remaining；无合格窗口=100。
 */
private fun tightestRemaining(q: QuotaApi.Quota): Double {
    val vals = q.windows.filter { w ->
        !w.unlimited && !w.text && w.balance == null && !w.aside && !w.credits
    }.map { it.remaining }
    if (vals.isEmpty()) return 100.0
    return vals.minOrNull() ?: 100.0
}

/** 账号状态：error→红；基本用尽(<=1%)→红；<= 预警阈值(quotaAlertPct，默认 10)→橙；否则正常。与 QuotaWatcher 口径一致。 */
private fun accountSignal(q: QuotaApi.Quota, pct: Int): Signal {
    // 只有真正读失败才算 BAD；Bun 加载中的临时提示按无窗口数据（=OK）处理，
    // 不污染「快用完」筛选与计数。
    if (isRealError(q)) return Signal.BAD
    val rem = tightestRemaining(q)
    return when {
        rem <= 1.0 -> Signal.BAD
        rem <= pct.toDouble() -> Signal.WARN
        else -> Signal.OK
    }
}

/**
 * 错误聚合的 key：去掉动态数字（如 bun 报错里的 "(10s so far)" 每次都不同），
 * 否则同样的错误因为计时数字不一致聚不到一起，出现好几张一样的卡。
 */
private fun errorKey(error: String): String {
    val trimmed = error.trim().lowercase(Locale.ROOT)
    // 把 "(10s so far)"、"(30s so far)" 之类统一成 "(ns so far)"
    return Regex("\\(\\d+\\s*s\\s+so far\\)").replace(trimmed, "(ns so far)")
        .replace(Regex("\\d+\\s*(ms|s|min|seconds?)\\b"), "n$1")
}

/** 聚合错误卡里显示的账号名：provider + 打码账号。 */
private fun displayName(q: QuotaApi.Quota): String {
    val who = q.alias.ifBlank { q.user }
    return if (who.isNotBlank()) "${q.name.ifBlank { q.provider }} ${maskAccount(who)}"
    else q.name.ifBlank { q.provider }.ifBlank { "未知账号" }
}

/** 多条同文案读取失败聚合成一张卡：标题显示数量，文案折叠 2 行，点开列出账号。 */
@Composable
private fun ErrorGroupCard(errorText: String, names: List<String>, label: String = "读取失败") {
    var expanded by remember { mutableStateOf(false) }
    // 「无余额信息」是配置提示（key 不限量、中转站不返回余额），不是故障 → 用中性灰
    val neutral = label == "无余额信息"
    val accent = if (neutral) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
    val accentContainer = if (neutral) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.errorContainer
    val accentOnContainer = if (neutral) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onErrorContainer
    MagpieCard(Modifier.fillMaxWidth()) {
        Column {
            Box(Modifier.fillMaxWidth().height(3.dp).background(accentContainer))
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(accentContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.ErrorOutline, null,
                            tint = accentOnContainer, modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${names.size} 个账号$label",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(shape = RoundedCornerShape(6.dp), color = accentContainer) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall,
                            color = accentOnContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = accent,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (names.isNotEmpty()) {
                    TextButton(
                        onClick = { expanded = !expanded },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                        modifier = Modifier.height(26.dp),
                    ) {
                        Text(if (expanded) "收起账号列表" else "展开 ${names.size} 个账号", style = MaterialTheme.typography.labelSmall)
                    }
                    if (expanded) {
                        names.forEach { n ->
                            Text(
                                "· $n",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 邮箱 / 账号名中间打码：abc***@x.com、zh***n。 */
private fun maskAccount(raw: String): String {
    val t = raw.trim()
    if (t.isEmpty()) return ""
    val at = t.indexOf('@')
    if (at > 0) {
        val local = t.substring(0, at)
        val domain = t.substring(at) // 含 @
        val keep = if (local.length <= 2) 1 else 2
        return local.take(keep) + "***" + domain
    }
    if (t.length <= 2) return t.take(1) + "***"
    val keep = if (t.length <= 4) 1 else 2
    val suffix = if (t.length <= 4) "" else t.takeLast(1)
    return t.take(keep) + "***" + suffix
}

private fun kindLabel(kind: String): String = when (kind.trim()) {
    "subscription" -> "订阅"
    "plan" -> "套餐"
    "balance" -> "余额"
    else -> kind.trim()
}

private fun walletText(w: QuotaApi.QuotaSpan): String {
    if (w.balanceText.isNotBlank()) return w.balanceText
    w.balance?.let { b ->
        val unit = if (w.unit.isNotBlank()) " ${w.unit}" else ""
        return "${fmtNum(b)}$unit 剩余"
    }
    return w.display
}

private fun fmtNum(v: Double): String {
    if (v == v.toLong().toDouble()) return v.toLong().toString()
    var s = "%.2f".format(Locale.US, v)
    s = s.trimEnd('0').trimEnd('.')
    return s
}

private fun pct(v: Double): String {
    val r = Math.round(v * 10.0) / 10.0
    return if (r == r.toLong().toDouble()) "${r.toLong()}%" else "$r%"
}

private fun absTime(i: Instant): String =
    DateTimeFormatter.ofPattern("M月d日 HH:mm").withZone(ZoneId.systemDefault()).format(i)

private fun resetText(i: Instant, now: Instant): String {
    val dur = Duration.between(now, i)
    val rel = when {
        dur.isNegative || dur.isZero -> "即将重置"
        dur.toMinutes() < 60L -> "${dur.toMinutes()} 分钟后重置"
        dur.toHours() < 24L -> "${dur.toHours()} 小时后重置"
        else -> "${dur.toDays()} 天后重置"
    }
    return "$rel · ${absTime(i)}"
}

// ───────── CSV 导出 ─────────

/** 文件名 quota-yyyyMMdd-HHmm.csv。 */
private fun quotaCsvName(): String =
    "quota-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").format(java.time.LocalDateTime.now()) + ".csv"

/** CSV 字段转义：含逗号/引号/换行时用双引号包裹，内部 " 变 ""。 */
private fun csvField(raw: String): String {
    val needs = raw.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
    return if (needs) "\"" + raw.replace("\"", "\"\"") + "\"" else raw
}

/**
 * 生成额度 CSV（含 UTF-8 BOM），返回 (文本, 数据行数)。
 * 列：provider,name,user(打码),kind,plan,window,usedPct,remainingPct,amount,limit,unit,resetsAt,error
 * 每个窗口一行；没有窗口的账号也写一行（window 及其余窗口字段留空，仍带 error）。
 */
private fun buildQuotaCsv(list: List<QuotaApi.Quota>): Pair<String, Int> {
    val header = listOf(
        "provider", "name", "user", "kind", "plan", "window",
        "usedPct", "remainingPct", "amount", "limit", "unit", "resetsAt", "error",
    )
    val sb = StringBuilder()
    sb.append('\uFEFF')
    sb.append(header.joinToString(","))
    sb.append("\r\n")
    var rows = 0
    for (q in list) {
        val userMasked = maskAccount(q.alias.ifBlank { q.user })
        val base = listOf(q.provider, q.name, userMasked, q.kind, q.plan)
        if (q.windows.isEmpty()) {
            val fields = base + listOf("", "", "", "", "", "", "", q.error)
            sb.append(fields.joinToString(",") { csvField(it) }).append("\r\n")
            rows++
        } else {
            for (w in q.windows) {
                val fields = base + listOf(
                    w.name.ifBlank { w.lane.ifBlank { "" } },
                    fmtNum(w.used),
                    fmtNum(w.remaining),
                    fmtNum(w.amount),
                    fmtNum(w.limit),
                    w.unit,
                    w.resetsAt ?: "",
                    q.error,
                )
                sb.append(fields.joinToString(",") { csvField(it) }).append("\r\n")
                rows++
            }
        }
    }
    return sb.toString() to rows
}


/**
 * 余额展示（含 sharedBalance 去重）。
 *
 * 上游 `/api/usage/quotas` 里，同一个账号下多个 key 会各自带一份 balance，并用
 * `sharedBalance` 标明「这份余额其实是账号的，已经记在另一个 key 上」。原来忽略它，
 * 4 个免费 key 就各画一次 $6.00，看起来像 4 个账号都有 6 美元 —— 金额是重的。
 */
@Composable
private fun BalanceLines(q: QuotaApi.Quota, muted: Boolean = false) {
    if (q.balance.isNotBlank()) {
        Spacer(Modifier.height(6.dp))
        val shared = q.sharedBalance.isNotBlank()
        Text(
            if (shared) "余额 ${q.balance}（账号共用，不重复计）" else "余额 ${q.balance}",
            style = if (shared || muted) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall,
            color = if (shared || muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
    }
    if (q.balanceSplit.isNotEmpty()) {
        q.balanceSplit.forEach { part ->
            val label = part.label.trim()
            val text = part.text.trim().ifBlank { part.percent?.let { pct(it) } ?: "" }
            val line = listOf(label, text).filter { it.isNotBlank() }.joinToString(" ")
            if (line.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    line,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 同一 provider 下多个 key 合并成的一张「账号卡」。
 *
 * 用户反馈：4 个「免费」原本 4 张卡、每张都写「余额 $6.00」，既重复也让人误以为有 4 份钱。
 * 现在一张卡：头部写 provider + 「N 个 key」，余额**相同只写一次**（标账号共用），
 * 不同才逐个 key 单独写（例如两个「我爱破解」$80 / $75）。
 */
@Composable
private fun ProviderCard(
    keys: List<QuotaApi.Quota>,
    now: Instant,
    alertPct: Int,
    trends: Map<String, List<Pair<String, Double>>>,
) {
    val worst = when {
        keys.any { accountSignal(it, alertPct) == Signal.BAD } -> Signal.BAD
        keys.any { accountSignal(it, alertPct) == Signal.WARN } -> Signal.WARN
        else -> Signal.OK
    }
    val provider = keys.first().provider.ifBlank { keys.first().name }
    // 只有「每个 key 都报出了余额，且完全相同」才认为它们是同一个账号的钱；
    // 若部分 key 没有余额，不能把缺的也算进同一个数里。
    val balances = keys.map { it.balance }
    val sameBalance = balances.all { it.isNotBlank() } && balances.distinct().size == 1
    // 余额相同 → 是同一账号的钱，只在头部写一次；不同 → 每个 key 各写各的
    val accountBalance = if (sameBalance) balances.first() else ""

    MagpieCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        provider.trim().take(1).uppercase().ifBlank { "?" },
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        provider.ifBlank { "未知账号" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (accountBalance.isNotBlank()) "${keys.size} 个 key · 账号余额 $accountBalance"
                        else "${keys.size} 个 key",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                // 全是「加载中」的 provider（如 3 个 WorkBuddy）要显示加载中，
                // 不能因为无窗口数据就显示「正常」——与单卡 AccountCard 口径一致
                val allTransient = keys.isNotEmpty() && keys.all { it.error.isNotBlank() && isTransientError(it.error) }
                StatusBadge(worst, isError = false, transient = allTransient)
            }

            keys.forEachIndexed { i, q ->
                if (i > 0) {
                    HorizontalDivider(
                        Modifier.padding(top = 8.dp, bottom = 2.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
                val who = q.alias.ifBlank { q.user }
                if (who.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        maskAccount(who),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (q.error.isNotBlank()) {
                    // 同一 provider 下混着「加载中」的 key（如 WorkBuddy 的 bun 未就绪）：
                    // 中性灰一行说明，不标红、不丢信息
                    Spacer(Modifier.height(6.dp))
                    Text(
                        q.error.trim(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    q.windows.forEach { w -> WindowRow(w, now, alertPct) }
                    // 余额相同已在头部统一写过，这里不再重复
                    if (!sameBalance) BalanceLines(q)
                    TrendLine(trends[trendKey(q)].orEmpty())
                }
            }
        }
    }
}

/** 当前 APK 是否带 Bun 插件运行时（轻量包为 false）。 */
private fun hasBunRuntime(ctx: android.content.Context): Boolean =
    runCatching {
        java.io.File(ctx.applicationInfo.nativeLibraryDir, "libmagpiebun.so").exists()
    }.getOrDefault(true)

/** 趋势数据 key：provider|账号指纹，与 QuotaHistory.seriesAll 的分组键一致。 */
private fun trendKey(q: QuotaApi.Quota): String =
    "${q.provider}|${QuotaHistory.acctKey(q.user)}"

/**
 * 近 7 天「最紧张窗口剩余」迷你趋势：一条 40dp 高的折线 + 首尾日期。
 * 纯 Canvas 手画，不引图表库；不足 2 天数据时不画（[QuotaHistory.hasTrend] 同口径）。
 */
@Composable
private fun TrendLine(points: List<Pair<String, Double>>) {
    if (points.size < 2) return
    val cs = MaterialTheme.colorScheme
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "近 ${points.size} 天",
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.width(64.dp),
        )
        Spacer(Modifier.width(6.dp))
        androidx.compose.foundation.Canvas(
            Modifier.weight(1f).height(34.dp),
        ) {
            val n = points.size
            val dx = if (n > 1) size.width / (n - 1) else size.width
            // y：0% 在底，100% 在顶
            fun yOf(r: Double): Float {
                val t = (r / 100.0).coerceIn(0.0, 1.0).toFloat()
                return size.height - t * size.height
            }
            val path = androidx.compose.ui.graphics.Path()
            points.forEachIndexed { i, (_, r) ->
                val x = dx * i
                val y = yOf(r)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path,
                color = cs.primary,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f),
            )
            // 末点画一个圆，强调「现在」
            val last = points.last().second
            drawCircle(
                color = cs.primary,
                radius = 3.5f,
                center = androidx.compose.ui.geometry.Offset(dx * (n - 1), yOf(last)),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            points.first().first.let { if (it.length >= 10) it.substring(5) else it } + " → 今",
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
        )
    }
}

/** 轻量包提示：装了不含 libmagpiebun.so 的包时，插件类供应商的额度读不出来，得说清楚。 */
@Composable
private fun LightPackageHint(ctx: android.content.Context, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "当前为轻量包 · 不含 JS 插件运行时；插件类供应商（如 WorkBuddy）的额度读不出来，换标准包可解",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                Text("知道了", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
