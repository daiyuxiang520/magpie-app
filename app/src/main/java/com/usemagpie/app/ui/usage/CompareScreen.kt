package com.usemagpie.app.ui.usage

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.CompareStats
import com.usemagpie.app.ui.theme.DesignTokens
import com.usemagpie.app.ui.theme.MagpieCard
import com.usemagpie.app.ui.theme.MagpieStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/* DesignTokens 只定义间距/圆角/字号/高度/动效，不含「线宽」刻度：这两档统一收在这里。 */
private val HairlineWidth = 1.dp
private val ProgressStrokeWidth = 2.dp

/**
 * 模型 / 上游对比页（路由 compare，归在 ui/usage 包）。
 *
 * 数据来自本机 usage.jsonl 的 model×provider 交叉聚合（[CompareStats]）。
 * 交互：近 7 / 30 天切换（rememberSaveable 记忆）→ 排序切换（延迟↑ / 成功率↓ / 请求↓，rememberSaveable）
 *       → 横向可滚动的模型 chip 选择 → 每个上游一行表格（供应商 / 请求数 / 成功率 / 平均延迟 / P95，
 *       成功率与延迟按好坏上色）。页内对 rows 做相对排序，不改数据层。
 *
 * 注：刻意不用 LinearProgressIndicator / FlowRow（不同 M3 版本签名/experimental 会飘），
 *     横滚 chip 用 Row(Modifier.horizontalScroll(rememberScrollState()))。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompareScreen(nav: NavController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    // 用 rememberSaveable：进程重建（旋转/被回收重建）后仍保留天数与排序选择
    var days by rememberSaveable { mutableStateOf(30) }
    var sortOrdinal by rememberSaveable { mutableStateOf(SortMode.LATENCY_ASC.ordinal) }
    var groups by remember { mutableStateOf<List<CompareStats.ModelGroup>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var selectedModel by remember { mutableStateOf<String?>(null) }

    val sort = SortMode.values().getOrElse(sortOrdinal) { SortMode.LATENCY_ASC }

    // SAF 建文件后再写：用户选好位置后把当前 days 下所有 model×provider 行导出成 CSV
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val g = groups
            val d = days
            val rowCount = g.sumOf { it.rows.size.toLong() }
            // 构建 + 写盘都放 IO 线程，避免大表导出时卡主线程
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val text = buildCompareCsv(g, d)
                    ctx.contentResolver.openOutputStream(uri, "wt")?.use {
                        it.write(text.toByteArray(Charsets.UTF_8))
                    } != null
                }.getOrDefault(false)
            }
            Toast.makeText(
                ctx,
                if (ok) AppStrings.g(R.string.usage_export_done_rows, rowCount) else AppStrings.g(R.string.usage_export_failed),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    suspend fun reload(d: Int) {
        loading = true
        error = null
        try {
            val g = CompareStats.computeAsync(ctx, d)
            groups = g
            val cur = selectedModel
            // 默认选中「第一个有对比数据（>=2 上游）」的模型；否则退回第一个
            selectedModel = when {
                cur != null && g.any { it.model == cur } -> cur
                else -> (g.firstOrNull { it.rows.size >= 2 } ?: g.firstOrNull())?.model
            }
            loading = false
        } catch (e: CancellationException) {
            // 快速切 7/30 天会取消上一轮任务：这是正常取消，不能当错误显示
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
            loading = false
        }
    }

    LaunchedEffect(days) { reload(days) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            stringResource(R.string.usage_compare_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        Text(
                            stringResource(R.string.usage_compare_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.usage_common_back))
                    }
                },
                actions = {
                    IconButton(
                        onClick = { exportLauncher.launch(csvFileName(days)) },
                        enabled = groups.isNotEmpty() && !loading,
                    ) { Icon(Icons.Default.FileDownload, stringResource(R.string.usage_export_csv)) }
                    IconButton(onClick = { scope.launch { reload(days) } }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.usage_common_refresh))
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // 筛选区：天数 + 排序收进同一张卡，作为一整块视觉单元（圆角/内距走 DesignTokens）
            FilterPanel(
                days = days,
                sortOrdinal = sortOrdinal,
                onDays = { days = it },
                onSort = { sortOrdinal = it },
            )
            Spacer(Modifier.height(DesignTokens.CardStack))

            when {
                loading && groups.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(DesignTokens.IconLarge), strokeWidth = ProgressStrokeWidth)
                        Spacer(Modifier.height(DesignTokens.RowGap))
                        Text(
                            stringResource(R.string.usage_compare_loading),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // 只有完全没有数据时才整屏错误；有旧数据就保留表格 + 顶部一行提示
                groups.isEmpty() -> if (error != null) {
                    ErrorState(error ?: "") { scope.launch { reload(days) } }
                } else {
                    EmptyCompare(days)
                }

                else -> {
                    val current = groups.firstOrNull { it.model == selectedModel } ?: groups.first()
                    AnimatedVisibility(
                        visible = error != null,
                        enter = fadeIn(tween(DesignTokens.MotionShort)),
                        exit = fadeOut(tween(DesignTokens.MotionShort)),
                    ) {
                        InlineErrorBar(error ?: "") { scope.launch { reload(days) } }
                    }
                    ModelChipRow(groups, current.model) { selectedModel = it }
                    // 相对排序在 UI 层做：拿数据层的 ModelGroup.rows 再按当前排序模式排一遍
                    val sortedRows = sortRows(current.rows, sort)
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = DesignTokens.PageSide,
                            end = DesignTokens.PageSide,
                            top = DesignTokens.RowGapTight,
                            bottom = DesignTokens.CardStack + DesignTokens.CardStack,
                        ),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.CardStack),
                    ) {
                        item(key = "table") { ModelTable(sortedRows) }
                        item(key = "note") { FooterNote(days) }
                    }
                }
            }
        }
    }
}

/** 数据行的相对排序枚举；默认 [LATENCY_ASC]（延迟越低越好）。只影响当前页面渲染顺序，不改数据层。 */
private enum class SortMode {
    LATENCY_ASC,
    OKRATE_DESC,
    REQ_DESC,
}

/** 排序标签的本地化取键：enum 本身是非 composable，故在 composable 里把枚举映射到资源键。 */
@Composable
private fun sortLabel(m: SortMode): String = stringResource(
    when (m) {
        SortMode.LATENCY_ASC -> R.string.usage_compare_sort_latency
        SortMode.OKRATE_DESC -> R.string.usage_compare_sort_okrate
        SortMode.REQ_DESC -> R.string.usage_compare_sort_req
    }
)

/** 按 [mode] 对某个模型的各 provider 行重新排序（返回新 List，不改原数据）。
 *  avgMs<=0 = 该 provider 无有效延迟，统一当作 Long.MAX_VALUE 排最后（别让它冒充最快）。 */
private fun sortRows(rows: List<CompareStats.Row>, mode: SortMode): List<CompareStats.Row> = when (mode) {
    SortMode.LATENCY_ASC -> rows.sortedBy { if (it.avgMs <= 0L) Long.MAX_VALUE else it.avgMs }
    SortMode.OKRATE_DESC -> rows.sortedWith(
        compareByDescending<CompareStats.Row> { it.okRate }
            .thenBy { if (it.avgMs <= 0L) Long.MAX_VALUE else it.avgMs }
    )
    SortMode.REQ_DESC -> rows.sortedWith(
        compareByDescending<CompareStats.Row> { it.req }
            .thenBy { if (it.avgMs <= 0L) Long.MAX_VALUE else it.avgMs }
    )
}

/** 有旧数据但刷新失败时的顶部一行提示（不遮住表格）。 */
@Composable
private fun InlineErrorBar(msg: String, onRetry: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = DesignTokens.PageSide, end = DesignTokens.RowGap, top = DesignTokens.RowGapTight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Default.ErrorOutline, null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(DesignTokens.IconSmall),
        )
        Spacer(Modifier.width(DesignTokens.RowGapTight))
        Text(
            stringResource(R.string.usage_compare_refresh_failed, msg),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        TextButton(onClick = onRetry) {
            Text(
                stringResource(R.string.usage_common_retry),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 顶部筛选卡：天数切换 + 排序切换。
 * 独立成卡让筛选控件与下方表格形成清晰的两层，留白统一走 DesignTokens。
 */
@Composable
private fun FilterPanel(
    days: Int,
    sortOrdinal: Int,
    onDays: (Int) -> Unit,
    onSort: (Int) -> Unit,
) {
    MagpieCard(Modifier.fillMaxWidth().padding(horizontal = DesignTokens.PageSide)) {
        Column(
            Modifier.fillMaxWidth().padding(
                horizontal = DesignTokens.CardInsideH,
                vertical = DesignTokens.CardInside,
            )
        ) {
            DaysSwitch(days, onDays)
            Spacer(Modifier.height(DesignTokens.RowGap))
            SortSwitch(sortOrdinal, onSort)
        }
    }
}

@Composable
private fun DaysSwitch(cur: Int, onPick: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.RowGap),
    ) {
        listOf(7 to stringResource(R.string.usage_compare_range_7d), 30 to stringResource(R.string.usage_compare_range_30d)).forEach { (d, label) ->
            val sel = cur == d
            OutlinedButton(
                onClick = { onPick(d) },
                shape = RoundedCornerShape(DesignTokens.RadiusControl),
                modifier = Modifier.weight(1f).height(DesignTokens.ControlHeightSmall),
                contentPadding = PaddingValues(horizontal = DesignTokens.RowGap),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (sel) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                    contentColor = if (sel) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                ),
                border = BorderStroke(
                    HairlineWidth,
                    if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SortSwitch(cur: Int, onPick: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.RowGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SortMode.values().forEachIndexed { idx, m ->
            val sel = cur == idx
            FilterChip(
                selected = sel,
                onClick = { onPick(idx) },
                shape = RoundedCornerShape(DesignTokens.RadiusControl),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ),
                label = {
                    Text(
                        sortLabel(m),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}

@Composable
private fun ModelChipRow(
    groups: List<CompareStats.ModelGroup>,
    selected: String,
    onPick: (String) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = DesignTokens.PageSide)
            .padding(bottom = DesignTokens.RowGap),
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.RowGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        groups.forEach { g ->
            val sel = g.model == selected
            FilterChip(
                selected = sel,
                onClick = { onPick(g.model) },
                shape = RoundedCornerShape(DesignTokens.RadiusControl),
                // 选中态更明显：primaryContainer 底色 + primary 边框
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                border = BorderStroke(
                    HairlineWidth,
                    if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
                label = {
                    Text(
                        g.model,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                    )
                },
                trailingIcon = {
                    Text(
                        "${g.rows.size}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (sel) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}

@Composable
private fun ModelTable(rows: List<CompareStats.Row>) {
    MagpieCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth()
                .animateContentSize(tween(DesignTokens.MotionNormal))
                .padding(vertical = DesignTokens.RowGap),
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = DesignTokens.CardInsideH)) {
                TableHeader()
            }
            ThinDivider()
            rows.forEachIndexed { i, row ->
                if (i > 0) ThinDivider()
                Row(
                    Modifier.fillMaxWidth()
                        // 第一行是当前排序下的最优上游：用主色容器做一点极轻的高亮
                        .background(
                            if (i == 0) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                            else Color.Transparent
                        )
                        .padding(horizontal = DesignTokens.CardInsideH, vertical = DesignTokens.RowGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ProviderRow(row)
                }
            }
        }
    }
}

@Composable
private fun ThinDivider() {
    Box(
        Modifier.fillMaxWidth().height(HairlineWidth)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    )
}

@Composable
private fun TableHeader() {
    Row(
        Modifier.fillMaxWidth().padding(vertical = DesignTokens.RowGapTight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HeaderCell(stringResource(R.string.usage_compare_header_provider), 1.6f, TextAlign.Start)
        HeaderCell(stringResource(R.string.usage_compare_header_req), 0.9f, TextAlign.End)
        HeaderCell(stringResource(R.string.usage_compare_header_okrate), 1.0f, TextAlign.End)
        HeaderCell(stringResource(R.string.usage_compare_header_avg), 0.9f, TextAlign.End)
        HeaderCell("P95", 0.9f, TextAlign.End)
    }
}

@Composable
private fun RowScope.HeaderCell(text: String, w: Float, align: TextAlign) {
    Text(
        text,
        Modifier.weight(w),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = align,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun RowScope.ProviderRow(row: CompareStats.Row) {
    Text(
        row.provider,
        Modifier.weight(1.6f),
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    CellText("${row.req}", 0.9f, MaterialTheme.colorScheme.onSurface, FontWeight.Normal)
    CellText(fmtRate(row.okRate, row.req), 1.0f, okRateColor(row.okRate, row.req), FontWeight.SemiBold)
    CellText(fmtMs(row.avgMs), 0.9f, latencyColor(row.avgMs), FontWeight.Normal)
    CellText(fmtMs(row.p95Ms), 0.9f, MaterialTheme.colorScheme.onSurfaceVariant, FontWeight.Normal)
}

@Composable
private fun RowScope.CellText(text: String, w: Float, color: Color, fw: FontWeight) {
    Text(
        text,
        Modifier.weight(w),
        style = MaterialTheme.typography.bodySmall,
        color = color,
        fontWeight = fw,
        fontFamily = FontFamily.Monospace,
        textAlign = TextAlign.End,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun FooterNote(days: Int) {
    Text(
        stringResource(R.string.usage_compare_footer, days),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun EmptyCompare(days: Int) {
    Column(
        Modifier.fillMaxSize().padding(DesignTokens.CardStack + DesignTokens.CardStack),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Default.ErrorOutline, null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(DesignTokens.IconLarge),
        )
        Spacer(Modifier.height(DesignTokens.RowGap))
        Text(
            stringResource(R.string.usage_compare_empty_recent, days),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(DesignTokens.RowGapTight))
        Text(
            stringResource(R.string.usage_compare_empty_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ErrorState(msg: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(DesignTokens.CardStack + DesignTokens.CardStack),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(DesignTokens.IconLarge))
        Spacer(Modifier.height(DesignTokens.RowGap))
        Text(
            stringResource(R.string.usage_compare_error),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(DesignTokens.RowGapTight))
        Text(
            msg,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(DesignTokens.CardStack))
        Button(onClick = onRetry) {
            Text(
                stringResource(R.string.usage_common_retry),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 成功率上色：>=99% 绿、>=90% 橙、其余红；无请求灰色。 */
@Composable
private fun okRateColor(rate: Double, req: Long): Color {
    if (req <= 0L) return MaterialTheme.colorScheme.onSurfaceVariant
    return when {
        rate >= 0.99 -> MagpieStatus.success
        rate >= 0.90 -> MagpieStatus.warning
        else -> MaterialTheme.colorScheme.error
    }
}

/** 延迟上色：越低越好，<=800ms 绿、<=2000ms 橙、其余红；无样本灰。 */
@Composable
private fun latencyColor(ms: Long): Color = when {
    ms <= 0L -> MaterialTheme.colorScheme.onSurfaceVariant
    ms <= 800L -> MagpieStatus.success
    ms <= 2000L -> MagpieStatus.warning
    else -> MaterialTheme.colorScheme.error
}

private fun fmtRate(rate: Double, req: Long): String =
    if (req <= 0L) "—" else "%.1f%%".format(rate * 100.0)

private fun fmtMs(ms: Long): String = when {
    ms <= 0L -> "—"
    ms >= 1000L -> "%.1fs".format(ms / 1000.0)
    else -> "${ms}ms"
}

/** CSV 单元格转义：含逗号/引号/换行时用双引号包裹，内部引号翻倍。 */
private fun csvCell(raw: String): String {
    val s = raw.trim()
    return if (s.isEmpty() || s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
        "\"" + s.replace("\"", "\"\"") + "\""
    } else s
}

/**
 * 导出 CSV：当前 [days] 窗口下所有 model×provider 行（不受选中模型 / 排序影响）。
 * 列：model,provider,req,ok,fail,okRate,avgMs,p95Ms,days；UTF-8 BOM + CRLF 换行。
 */
private fun buildCompareCsv(groups: List<CompareStats.ModelGroup>, days: Int): String {
    val sb = StringBuilder(4096)
    sb.append('\uFEFF') // UTF-8 BOM：Excel 直接打开不乱码
    sb.append("model,provider,req,ok,fail,okRate,avgMs,p95Ms,days\r\n")
    for (g in groups) {
        for (r in g.rows) {
            sb.append(csvCell(r.model)).append(',')
            sb.append(csvCell(r.provider)).append(',')
            sb.append(r.req).append(',')
            sb.append(r.ok).append(',')
            sb.append(r.fail).append(',')
            sb.append(csvCell(fmtRate(r.okRate, r.req))).append(',')
            sb.append(r.avgMs).append(',')
            sb.append(r.p95Ms).append(',')
            sb.append(days).append("\r\n")
        }
    }
    return sb.toString()
}

/** 导出文件名：compare-&lt;days&gt;d-yyyyMMdd.csv */
private fun csvFileName(days: Int): String {
    val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
    return "compare-${days}d-$stamp.csv"
}
