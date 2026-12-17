package com.usemagpie.app.ui.usage

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.Usage
import com.usemagpie.app.ui.theme.CardGap
import com.usemagpie.app.ui.theme.PagePad
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val CardShape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageScreen(nav: NavController, vm: UsageViewModel = viewModel()) {
    val days by vm.days.collectAsStateWithLifecycle()
    val summary by vm.summary.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    // SAF 建文件：用户选好位置后把 CSV 写进去
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = vm.exportCsv()
            val ok = runCatching {
                ctx.contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(text.toByteArray(Charsets.UTF_8))
                } != null
            }.getOrDefault(false)
            Toast.makeText(
                ctx,
                if (ok) AppStrings.g(R.string.usage_export_done_days, vm.days.value) else AppStrings.g(R.string.usage_export_failed),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.usage_usage_title)) },
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.usage_common_back)) } },
                actions = {
                    // 同一模型走不同上游的延迟/成功率对比：入口放在用量页，数据同源 usage.jsonl
                    TextButton(onClick = { nav.navigate("compare") }) {
                        Text(stringResource(R.string.usage_action_compare), style = MaterialTheme.typography.labelLarge)
                    }
                    IconButton(onClick = { exportLauncher.launch(vm.csvFileName()) }) {
                        Icon(Icons.Default.FileDownload, stringResource(R.string.usage_export_csv))
                    }
                    IconButton(onClick = { vm.load() }, enabled = !loading) { Icon(Icons.Default.Refresh, stringResource(R.string.usage_common_refresh)) }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            SegmentedRow(days) { vm.setDays(it) }
            // 首次加载才铺整屏占位；切换区间时保留旧内容 + 顶部细进度条，避免整屏闪白。
            val s = summary
            if (s == null) {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.usage_loading_stats), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                return@Column
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (s.totalReq == 0L) {
                EmptyState(days)
                return@Column
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = PagePad, end = PagePad, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(CardGap),
            ) {
                item(key = "metrics") { MetricRow(s) }
                item(key = "chart") { DayChart(s.byDay) }
                item(key = "dayTable") { DayTable(s.byDayDetail) }
                item(key = "byModelTitle") { SectionTitle(stringResource(R.string.usage_section_by_model), stringResource(R.string.usage_section_top_n, minOf(12, s.byModel.size))) }
                items(s.byModel.take(12), key = { "m:" + it.model }) { m ->
                    BarRow(
                        name = m.model,
                        value = m.req,
                        max = s.totalReq,
                        detail = stringResource(R.string.usage_bar_in_out, Usage.fmtTokens(m.inTok), Usage.fmtTokens(m.outTok)),
                    )
                }
                if (s.byProvider.isNotEmpty()) {
                    item(key = "byProviderTitle") { SectionTitle(stringResource(R.string.usage_section_by_provider), null) }
                    items(s.byProvider, key = { "p:" + it.provider }) { p ->
                        BarRow(
                            name = p.provider,
                            value = p.req,
                            max = s.totalReq,
                            detail = stringResource(R.string.usage_ok_fail, p.req - p.fail, p.fail),
                            danger = p.fail > 0,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SegmentedRow(cur: Int, onPick: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = PagePad, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(1 to stringResource(R.string.usage_range_today), 7 to stringResource(R.string.usage_range_7d), 30 to stringResource(R.string.usage_range_30d)).forEach { (d, label) ->
            val sel = cur == d
            FilterChip(
                selected = sel,
                onClick = { onPick(d) },
                label = {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                },
                modifier = Modifier.weight(1f),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            )
        }
    }
}

@Composable
private fun SectionTitle(title: String, trailing: String?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        if (trailing != null) {
            Spacer(Modifier.weight(1f))
            Text(
                trailing,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun EmptyState(days: Int) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Default.Insights, null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(30.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.usage_empty_recent, days), style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.usage_empty_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MetricRow(s: Usage.Summary) {
    // 三格在 360dp 屏上各占 ~102dp：数字用 headlineSmall + 等宽数字，K/M 缩写不会换行。
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        MetricCard(stringResource(R.string.usage_metric_requests), "${s.totalReq}", stringResource(R.string.usage_ok_fail, s.okReq, s.failReq), Modifier.weight(1f), danger = s.failReq > 0)
        MetricCard(stringResource(R.string.usage_metric_input), Usage.fmtTokens(s.inTok), "tokens", Modifier.weight(1f))
        MetricCard(stringResource(R.string.usage_metric_output), Usage.fmtTokens(s.outTok), "tokens", Modifier.weight(1f))
    }
}

@Composable
private fun MetricCard(
    label: String,
    value: String,
    sub: String,
    mod: Modifier,
    danger: Boolean = false,
) {
    Card(mod, shape = CardShape) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                sub,
                style = MaterialTheme.typography.labelSmall,
                color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DayChart(byDay: List<Pair<String, Long>>) {
    if (byDay.isEmpty()) return
    val barColor = MaterialTheme.colorScheme.primary
    val todayColor = MaterialTheme.colorScheme.secondary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val maxV = (byDay.maxOfOrNull { it.second } ?: 0L).coerceAtLeast(1L)
    Card(Modifier.fillMaxWidth(), shape = CardShape) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.usage_daily_requests), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text(
                    stringResource(R.string.usage_peak, maxV),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(10.dp))
            Canvas(Modifier.fillMaxWidth().height(120.dp)) {
                val n = byDay.size
                // 逐日柱子按「等分槽位 + 55% 柱宽」算；只有 1 天时也不会算出负宽度（原来 days=1 图表是坏的）。
                val slot = size.width / n
                val bw = (slot * 0.55f).coerceIn(2f, 28f)
                val bottom = size.height - 1f
                val plotH = size.height - 14f
                // 三根水平参考线
                for (i in 1..3) {
                    val y = bottom - plotH * (i / 3f)
                    drawLine(gridColor.copy(alpha = 0.5f), Offset(0f, y), Offset(size.width, y), 1f)
                }
                byDay.forEachIndexed { i, (_, v) ->
                    val h = (v.toFloat() / maxV) * plotH
                    val x = slot * i + (slot - bw) / 2f
                    drawRoundRect(
                        color = if (i == n - 1) todayColor else barColor.copy(alpha = 0.85f),
                        topLeft = Offset(x, bottom - h),
                        size = Size(bw, h.coerceAtLeast(if (v > 0) 2f else 0f)),
                        cornerRadius = CornerRadius(3f, 3f),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(byDay.first().first, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (byDay.size > 1) {
                    Text(byDay.last().first, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun BarRow(
    name: String,
    value: Long,
    max: Long,
    detail: String,
    danger: Boolean = false,
) {
    val frac = if (max <= 0) 0f else (value.toFloat() / max).coerceIn(0f, 1f)
    val pct = (frac * 100).roundToInt()
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text("$value", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(
                "  $pct%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { frac },
            modifier = Modifier.fillMaxWidth().height(6.dp),
            color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
        Text(
            detail,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
