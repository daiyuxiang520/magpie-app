package com.usemagpie.app.ui.usage

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.usemagpie.app.core.Usage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageScreen(nav: NavController, vm: UsageViewModel = viewModel()) {
    val days by vm.days.collectAsStateWithLifecycle()
    val summary by vm.summary.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("用量") },
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                actions = { IconButton(onClick = { vm.load() }) { Icon(Icons.Default.Refresh, "刷新") } },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            SegmentedRow(days) { vm.setDays(it) }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            val s = summary
            if (s == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("加载中…") }
            } else if (s.totalReq == 0L) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("这个区间还没有请求记录", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    item { MetricRow(s) }
                    item { DayChart(s.byDay) }
                    item { Text("按模型", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
                    items(s.byModel.take(12)) { m -> BarRow(m.model, m.req, s.totalReq, "${m.req}  ·  入 ${Usage.fmtTokens(m.inTok)} 出 ${Usage.fmtTokens(m.outTok)}") }
                    if (s.byProvider.isNotEmpty()) {
                        item { Text("按供应商", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
                        items(s.byProvider) { p -> BarRow(p.provider, p.req, s.totalReq, "成功 ${p.req - p.fail} / 失败 ${p.fail}") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SegmentedRow(cur: Int, onPick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(1 to "今日", 7 to "7天", 30 to "30天").forEach { (d, label) ->
            val sel = cur == d
            if (sel) Button(onClick = { onPick(d) }, modifier = Modifier.weight(1f)) { Text(label) }
            else OutlinedButton(onClick = { onPick(d) }, modifier = Modifier.weight(1f)) { Text(label) }
        }
    }
}

@Composable
private fun MetricRow(s: Usage.Summary) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        MetricCard("请求", "${s.totalReq}", "成功 ${s.okReq} · 失败 ${s.failReq}", Modifier.weight(1f))
        MetricCard("输入", Usage.fmtTokens(s.inTok), "tokens", Modifier.weight(1f))
        MetricCard("输出", Usage.fmtTokens(s.outTok), "tokens", Modifier.weight(1f))
    }
}

@Composable
private fun MetricCard(label: String, value: String, sub: String, mod: Modifier) {
    Card(mod) {
        Column(Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun DayChart(byDay: List<Pair<String, Long>>) {
    if (byDay.isEmpty()) return
    val barColor = MaterialTheme.colorScheme.primary
    val maxV = (byDay.maxOfOrNull { it.second } ?: 0L).coerceAtLeast(1L)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text("每日请求", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Canvas(Modifier.fillMaxWidth().height(120.dp)) {
                val n = byDay.size
                val gap = size.width / (n * 1.6f)
                val bw = (size.width - gap * (n + 1)) / n
                byDay.forEachIndexed { i, (_, v) ->
                    val h = (v.toFloat() / maxV) * (size.height - 20f)
                    val x = gap + i * (bw + gap)
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(x, size.height - h),
                        size = androidx.compose.ui.geometry.Size(bw, h),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(4f, 4f),
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(byDay.first().first, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(byDay.last().first, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun BarRow(name: String, value: Long, max: Long, detail: String) {
    val frac = if (max <= 0) 0f else (value.toFloat() / max).coerceIn(0f, 1f)
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Text(name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text("$value", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().height(6.dp))
        Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
