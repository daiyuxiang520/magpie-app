package com.usemagpie.app.ui.usage

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.usemagpie.app.R
import com.usemagpie.app.core.Usage
import com.usemagpie.app.ui.theme.DesignTokens
import com.usemagpie.app.ui.theme.MagpieCard

/* DesignTokens 没有「线宽」刻度：分隔线统一这一档。 */
private val DividerWidth = 1.dp

/*
 * 按天明细表：日期 / 请求 / 成功 / 失败 / 入token / 出token。
 *
 * 360dp 宽屏下的列宽：外层 PageSide 16dp 列表内边距 + 卡片 CardInsideH 14dp 内边距 → 可用约 300dp。
 * 6 列按权重分（合计 5.3），最窄的「成功/失败」约 42dp，够放 4 位数字；
 * 全部 maxLines = 1 + Ellipsis，token 用 Usage.fmtTokens 缩写，不会撑破行。
 *
 * 视觉：卡片走全 App 统一的 [MagpieCard]（白底 + 1dp 细边框），
 * 间距/圆角/动效全部从 [DesignTokens] 取；行间用极淡的分隔线，最小化视线噪音。
 */
private const val W_DAY = 1.20f
private const val W_REQ = 0.90f
private const val W_OK = 0.80f
private const val W_FAIL = 0.80f
private const val W_IN = 0.80f
private const val W_OUT = 0.80f

@Composable
internal fun DayTable(all: List<Usage.DayAgg>) {
    // 最近一天在最上面；没请求的日子不占行（柱状图里已经能看出空档）。
    val rows = all.asReversed().filter { it.req > 0 }
    if (rows.isEmpty()) return
    val totalReq = rows.sumOf { it.req }
    MagpieCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth()
                .animateContentSize(tween(DesignTokens.MotionNormal))
                .padding(vertical = DesignTokens.CardInside),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = DesignTokens.CardInsideH),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.usage_day_table_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(DesignTokens.RowGap))
                Text(
                    stringResource(R.string.usage_day_table_summary, rows.size, totalReq),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(DesignTokens.RowGap))
            TableRow(
                day = stringResource(R.string.usage_col_day), req = stringResource(R.string.usage_col_req), ok = stringResource(R.string.usage_col_ok), fail = stringResource(R.string.usage_col_fail),
                inTok = stringResource(R.string.usage_col_in_tok), outTok = stringResource(R.string.usage_col_out_tok),
                header = true, danger = false,
            )
            Box(
                Modifier.fillMaxWidth()
                    .padding(horizontal = DesignTokens.CardInsideH)
                    .height(DividerWidth)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            )
            rows.forEachIndexed { i, r ->
                if (i > 0) {
                    Box(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = DesignTokens.CardInsideH)
                            .height(DividerWidth)
                            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    )
                }
                TableRow(
                    day = r.day,
                    req = r.req.toString(),
                    ok = r.ok.toString(),
                    fail = r.fail.toString(),
                    inTok = Usage.fmtTokens(r.inTok),
                    outTok = Usage.fmtTokens(r.outTok),
                    header = false,
                    danger = r.fail > 0,
                )
            }
        }
    }
}

@Composable
private fun TableRow(
    day: String,
    req: String,
    ok: String,
    fail: String,
    inTok: String,
    outTok: String,
    header: Boolean,
    danger: Boolean,
) {
    val style: TextStyle =
        if (header) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall
    val fw = if (header) FontWeight.Medium else FontWeight.Normal
    val fg: Color =
        if (header) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
    val failColor = if (danger) MaterialTheme.colorScheme.error else fg

    Row(
        Modifier.fillMaxWidth().padding(
            horizontal = DesignTokens.CardInsideH,
            vertical = if (header) DesignTokens.RowGapTight else DesignTokens.RowGap,
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.RowGapTight),
    ) {
        Cell(day, W_DAY, TextAlign.Start, style, fg, fw)
        Cell(req, W_REQ, TextAlign.End, style, fg, fw)
        Cell(ok, W_OK, TextAlign.End, style, fg, fw)
        Cell(fail, W_FAIL, TextAlign.End, style, failColor, fw)
        Cell(inTok, W_IN, TextAlign.End, style, fg, fw)
        Cell(outTok, W_OUT, TextAlign.End, style, fg, fw)
    }
}

@Composable
private fun RowScope.Cell(
    text: String,
    weight: Float,
    align: TextAlign,
    style: TextStyle,
    color: Color,
    fontWeight: FontWeight,
) {
    Text(
        text = text,
        modifier = Modifier.weight(weight),
        style = style,
        color = color,
        fontWeight = fontWeight,
        fontFamily = FontFamily.Monospace,
        textAlign = align,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
