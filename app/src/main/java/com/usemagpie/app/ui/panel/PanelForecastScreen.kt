package com.usemagpie.app.ui.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.usemagpie.app.core.UsageForecast
import com.usemagpie.app.ui.theme.MagpieCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToLong

/**
 * 用量预测原生页 —— 团队契约「任务2」。
 *
 * 数据源是本机 usage.jsonl（[com.usemagpie.app.core.GatewayManager.usageFile]），
 * 由 [UsageForecast.compute] 流式按行读、按天聚合，不依赖面板 API。
 * 页面三张 metric（今日请求 / 本月预计 / 距每日上限）+ 纯 Compose 柱状图 + 口径说明。
 * 进度条/柱子都用 Box 手画，不用 LinearProgressIndicator、不用 FlowRow。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PanelForecastScreen(nav: NavController) {
    var fc by remember { mutableStateOf<UsageForecast.Forecast?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    /** 预测口径：true=近 7 天日均（默认），false=近 24h 速率。只影响「本月预计」和「距上限小时数」。 */
    var useDay7 by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    suspend fun load() {
        loading = true
        error = null
        try {
            fc = withContext(Dispatchers.IO) { UsageForecast.compute(nav.context) }
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            loading = false
        }
    }

    LaunchedEffect(Unit) { load() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "用量预测",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        Text(
                            "按最近速度估算 · 本地 usage.jsonl",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { scope.launch { load() } }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, "刷新")
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            when {
                loading && fc == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.height(10.dp))
                        Text("统计 usage.jsonl…", style = MaterialTheme.typography.bodySmall)
                    }
                }

                error != null && fc == null -> Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.height(10.dp))
                    Text("用量统计失败", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        error ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = { scope.launch { load() } }) { Text("重试") }
                }

                fc != null -> ForecastContent(fc!!, useDay7, { useDay7 = it })
            }
        }
    }
}

@Composable
private fun ForecastContent(
    fc: UsageForecast.Forecast,
    useDay7: Boolean,
    onToggleMode: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    // 每帧直接算：跨月后 lengthOfMonth() 会变（remember 无 key 会一直停在首次的月份）
    val daysInMonth = LocalDate.now().lengthOfMonth()

    // 口径切换只影响「本月预计」和「距上限小时数」：7 天日均 vs 今日「近 24h」速率。
    // 全部在 UI 层用 core 已有字段（perDay7 / perHour / monthProjected / hoursToLimit）换算，不改 core。
    val monthProj: Long
    val hoursToLimit: Double
    if (useDay7) {
        monthProj = fc.monthProjected                              // core 已按近 7 天日均算好
        val hourly = fc.perDay7 / 24.0                             // 7 天日均折算成每小时
        hoursToLimit = when {
            fc.dailyLimit <= 0 -> -1.0
            fc.remainToday <= 0L -> 0.0
            hourly > 0.0 -> fc.remainToday / hourly
            else -> -1.0
        }
    } else {
        monthProj = Math.round(fc.perHour * 24.0 * daysInMonth)    // 近 24h 速率外推整月
        hoursToLimit = fc.hoursToLimit                             // core 的 hoursToLimit 本就是按今日 perHour
    }
    val monthLow = Math.round(monthProj * 0.75)
    val monthHigh = Math.round(monthProj * 1.25)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 口径切换：FilterChip（默认「近 7 天日均」）
        Column {
            Text("预测口径", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !useDay7,
                    onClick = { onToggleMode(false) },
                    label = { Text("近 24h 速率") },
                )
                FilterChip(
                    selected = useDay7,
                    onClick = { onToggleMode(true) },
                    label = { Text("近 7 天日均") },
                )
            }
        }

        // 2 + 1 三张 metric 卡
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCard(
                title = "今日请求",
                value = fmtCount(fc.todayReq),
                caption = "成功 ${fmtCount(fc.todayOk)} · 失败 ${fmtCount(fc.todayFail)}",
                modifier = Modifier.weight(1f),
            )
            MetricCard(
                title = "本月预计",
                value = "~${fmtCount(monthProj)}",
                caption = "±25%：${fmtCount(monthLow)} ~ ${fmtCount(monthHigh)}",
                modifier = Modifier.weight(1f),
            )
        }

        val limitWarn: Boolean
        val limitValue: String
        val limitCaption: String
        if (fc.dailyLimit <= 0) {
            limitWarn = false
            limitValue = "未设置每日上限"
            limitCaption = "可在设置里开启「每日请求上限」，这里会算还剩多少请求 / 多少小时到上限"
        } else if (fc.remainToday <= 0L) {
            limitWarn = true
            limitValue = "已达每日上限"
            limitCaption = "今日 ${fmtCount(fc.todayReq)} / ${fmtCount(fc.dailyLimit.toLong())} 请求"
        } else {
            val hText = if (hoursToLimit >= 0.0) "约 ${fmtHours(hoursToLimit)}到上限" else "当前口径速率不足，暂无法估算小时"
            limitWarn = fc.remainToday.toDouble() < fc.dailyLimit * 0.2
            limitValue = "剩 ${fmtCount(fc.remainToday)} 请求"
            limitCaption = "每日上限 ${fmtCount(fc.dailyLimit.toLong())} · $hText"
        }
        MetricCard(
            title = "距每日上限",
            value = limitValue,
            caption = limitCaption,
            modifier = Modifier.fillMaxWidth(),
            valueColor = if (limitWarn) cs.error else cs.onSurface,
        )

        WeekChart(fc.days7)
        DetailCard(fc)
        NotesCard(fc, useDay7)

        Text(
            "数据来自本机 usage.jsonl；不含价格，只按请求数估算。预测按最近速度估算，仅供参照。",
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
        )
    }
}

/** 一张 metric 卡：标题 + 大数字 + 说明。 */
@Composable
private fun MetricCard(
    title: String,
    value: String,
    caption: String? = null,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    MagpieCard(modifier) {
        Column(Modifier.padding(14.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = valueColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (caption != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    caption,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 近 7 天柱状图：纯 Compose。每根柱 [Box] 宽度固定 18.dp，高度按 (req/max) 比例，
 * 底对齐到固定高度区域，下方是日期 + 数字 label。不用任何图表库。
 */
@Composable
private fun WeekChart(days: List<UsageForecast.Bucket>) {
    val cs = MaterialTheme.colorScheme
    val maxReq = (days.maxOfOrNull { it.req } ?: 0L).coerceAtLeast(1L)
    val chartHeight = 96.dp

    MagpieCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text("近 7 天每日请求", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                days.forEach { b ->
                    Column(
                        Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // 固定高度的绘图区，柱子底对齐 → 各列在同一基线上
                        Box(
                            Modifier.fillMaxWidth().height(chartHeight),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            val ratio = (b.req.toFloat() / maxReq.toFloat()).coerceIn(0f, 1f)
                            val barH = if (b.req <= 0L) 2.dp else maxOf(4.dp, chartHeight * ratio)
                            val barColor = if (b.req > 0L) cs.primary else cs.outlineVariant
                            Box(
                                Modifier
                                    .width(18.dp)
                                    .height(barH)
                                    .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                    .background(barColor),
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            b.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                        )
                        Text(
                            b.req.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 9.sp,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** 今日成功 / 失败 / 平均每小时 + 近 7 天日均。 */
@Composable
private fun DetailCard(fc: UsageForecast.Forecast) {
    val cs = MaterialTheme.colorScheme
    MagpieCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("今日明细", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatCell("成功", fmtCount(fc.todayOk), Modifier.weight(1f), cs.onSurface)
                StatCell(
                    "失败",
                    fmtCount(fc.todayFail),
                    Modifier.weight(1f),
                    if (fc.todayFail > 0L) cs.error else cs.onSurface,
                )
                StatCell("平均/小时", fmtPerHour(fc.perHour), Modifier.weight(1f), cs.onSurface)
            }
            Text(
                "近 7 天日均 ≈ ${fmtCount(fc.perDay7.roundToLong())} 请求/天 · 今日已过 ${fmtHours(fc.elapsedHours)}",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatCell(label: String, value: String, mod: Modifier, color: Color) {
    Column(mod, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = color,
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

/** 口径说明卡：把每个数字怎么来的写清楚；本月预计/距上限的文字随口径切换。 */
@Composable
private fun NotesCard(fc: UsageForecast.Forecast, useDay7: Boolean) {
    MagpieCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("口径说明", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            NoteLine("今日速率 = 今日请求 ÷ 今日已过 ${fmtHours(fc.elapsedHours)}（不足半小时按 0.5 小时算）")
            NoteLine("近 7 天日均 ≈ ${fmtCount(fc.perDay7.roundToLong())} 请求/天（今天按已过时长折算成整天后再平均）")
            if (useDay7) {
                NoteLine("本月预计 ≈ 近 7 天日均 × 本月天数，给出 ±25% 区间")
                NoteLine("距每日上限 = max(0, 每日上限 − 今日请求)，剩余小时 = 剩余请求 ÷ (近 7 天日均 ÷ 24)")
            } else {
                NoteLine("本月预计 ≈ 今日近 24h 速率 × 24 × 本月天数，给出 ±25% 区间")
                NoteLine("距每日上限 = max(0, 每日上限 − 今日请求)，剩余小时 = 剩余请求 ÷ 今日速率")
            }
        }
    }
}

@Composable
private fun NoteLine(text: String) {
    Row {
        Text(
            "· ",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---- 格式化工具 ----

private fun fmtCount(v: Long): String = String.format(Locale.US, "%,d", v)

private fun fmtPerHour(v: Double): String = String.format(Locale.US, "%.1f", v)

private fun fmtHours(h: Double): String {
    if (h < 0.0) return "—"
    return when {
        h < 1.0 -> String.format(Locale.US, "%.0f 分钟", h * 60)
        h < 24.0 -> String.format(Locale.US, "%.1f 小时", h)
        else -> String.format(Locale.US, "%.1f 天", h / 24.0)
    }
}
