package com.usemagpie.app.ui.usage

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.usemagpie.app.R
import com.usemagpie.app.core.Usage

/*
 * 按天明细表：日期 / 请求 / 成功 / 失败 / 入token / 出token。
 *
 * 360dp 宽屏下的列宽：外层 16dp 列表内边距 + 卡片 14dp 内边距 → 可用约 300dp。
 * 6 列按权重分（合计 5.3），最窄的「成功/失败」约 42dp，够放 4 位数字；
 * 全部 maxLines = 1 + Ellipsis，token 用 Usage.fmtTokens 缩写，不会撑破行。
 */
private const val W_DAY = 1.20f
private const val W_REQ = 0.90f
private const val W_OK = 0.80f
private const val W_FAIL = 0.80f
private const val W_IN = 0.80f
private const val W_OUT = 0.80f

private val DayTableShape = RoundedCornerShape(18.dp)

@Composable
internal fun DayTable(all: List<Usage.DayAgg>) {
    // 最近一天在最上面；没请求的日子不占行（柱状图里已经能看出空档）。
    val rows = all.asReversed().filter { it.req > 0 }
    if (rows.isEmpty()) return
    val totalReq = rows.sumOf { it.req }
    Card(Modifier.fillMaxWidth(), shape = DayTableShape) {
        Column(Modifier.padding(vertical = 12.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.usage_day_table_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    stringResource(R.string.usage_day_table_summary, rows.size, totalReq),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(8.dp))
            TableRow(
                day = stringResource(R.string.usage_col_day), req = stringResource(R.string.usage_col_req), ok = stringResource(R.string.usage_col_ok), fail = stringResource(R.string.usage_col_fail),
                inTok = stringResource(R.string.usage_col_in_tok), outTok = stringResource(R.string.usage_col_out_tok),
                header = true, danger = false,
            )
            Box(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            )
            rows.forEach { r ->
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
            horizontal = 14.dp,
            vertical = if (header) 3.dp else 6.dp,
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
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
        textAlign = align,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
