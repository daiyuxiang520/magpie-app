package com.usemagpie.app.ui.usage

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.usemagpie.app.R
import com.usemagpie.app.ui.theme.DesignTokens
import com.usemagpie.app.ui.theme.MagpieCard

/**
 * 失败明细页：最近的非 2xx 请求，按时间倒序，最多 200 条。
 * 只读展示，没有操作；返回走 popBackStack。
 *
 * 视觉：统一 [MagpieCard] 卡片（白底 + 1dp 细边框）、DesignTokens 间距/圆角/动效；
 * 进度条用 Box 手画（不用 LinearProgressIndicator）。所有 Text 都带 maxLines + Ellipsis。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FailuresScreen(nav: NavController, vm: FailuresViewModel = viewModel()) {
    val rows by vm.rows.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()

    val listNow = rows
    val subTitle = when {
        listNow == null -> ""
        listNow.size >= FailuresViewModel.MAX_ROWS ->
            stringResource(R.string.usage_failures_count_capped, FailuresViewModel.MAX_ROWS)
        else -> stringResource(R.string.usage_failures_count_all, listNow.size)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            stringResource(R.string.usage_failures_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (subTitle.isNotEmpty()) {
                            Text(
                                subTitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.usage_common_back))
                    }
                },
                actions = {
                    IconButton(onClick = { vm.load() }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.usage_common_refresh))
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (loading) {
                // 手画细进度条（不用 LinearProgressIndicator，跨 M3 版本签名不稳）
                Box(
                    Modifier.fillMaxWidth()
                        .height(DesignTokens.RadiusThin)
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
            val list = rows
            if (list == null) {
                // 首帧：还没读到数据
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.usage_failures_loading),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                return@Column
            }
            if (list.isEmpty()) {
                EmptyState()
                return@Column
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = DesignTokens.PageSide,
                    end = DesignTokens.PageSide,
                    top = DesignTokens.RowGap,
                    bottom = DesignTokens.CardStack + DesignTokens.CardStack,
                ),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.CardStack),
            ) {
                item(key = "analysis") {
                    val causes = analyzeFailures(list)
                    if (causes.isNotEmpty()) AnalysisCard(causes)
                }
                // 不指定 key：同毫秒同接口的重复失败行会撞 key 直接崩，交给默认的 index key
                items(list) { r ->
                    FailItem(r)
                }
            }
        }
    }
}

@Composable
private fun AnalysisCard(causes: List<FailCause>) {
    MagpieCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth()
                .animateContentSize(tween(DesignTokens.MotionNormal))
                .padding(horizontal = DesignTokens.CardInsideH, vertical = DesignTokens.CardInside),
        ) {
            Text(
                stringResource(R.string.usage_failures_analysis_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(DesignTokens.RowGap))
            causes.forEach { c ->
                val label = if (c.status == 500) "5xx" else c.status.toString()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(DesignTokens.RadiusTag),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            "$label ×${c.count}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(
                                horizontal = DesignTokens.RowGapTight,
                                vertical = DesignTokens.RowGapTight,
                            ),
                        )
                    }
                    Spacer(Modifier.width(DesignTokens.RowGap))
                    Text(
                        stringResource(c.title),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    stringResource(c.hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(DesignTokens.RowGap))
            }
        }
    }
}

@Composable
private fun FailItem(r: FailRow) {
    MagpieCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth()
                .padding(horizontal = DesignTokens.CardInsideH, vertical = DesignTokens.CardInside),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    r.timeText,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(DesignTokens.RowGap))
                Text(
                    r.model,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(DesignTokens.RowGap))
                Surface(
                    shape = RoundedCornerShape(DesignTokens.RadiusTag),
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Text(
                        if (r.status == 0) stringResource(R.string.usage_failures_no_response) else r.status.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(
                            horizontal = DesignTokens.RowGapTight,
                            vertical = DesignTokens.RowGapTight,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(DesignTokens.RowGapTight))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    r.provider,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(DesignTokens.RowGap))
                Text(
                    fmtMs(r.ms),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(DesignTokens.RowGap))
                Text(
                    r.ep.ifBlank { "—" },
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun EmptyState() {
    Column(
        Modifier.fillMaxSize().padding(DesignTokens.CardStack + DesignTokens.CardStack),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(DesignTokens.ControlHeight).clip(RoundedCornerShape(DesignTokens.RadiusInset))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.CheckCircle, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(DesignTokens.IconLarge),
            )
        }
        Spacer(Modifier.height(DesignTokens.RowGap))
        Text(
            stringResource(R.string.usage_failures_empty_title),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(DesignTokens.RowGapTight))
        Text(
            stringResource(R.string.usage_failures_empty_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 耗时写法：1s 以上换算成秒，避免一长串毫秒数挤掉接口。 */
private fun fmtMs(ms: Long): String = when {
    ms <= 0 -> "—"
    ms >= 10_000 -> "%.1fs".format(ms / 1000.0)
    else -> "${ms}ms"
}
