package com.usemagpie.app.ui.theme

import androidx.compose.ui.unit.dp

/**
 * 二级页面（用量 / 对比 / 失败明细 / 诊断等）的统一布局尺度。
 *
 * 背景：各二级页此前各自硬编码 16dp 水平内边距、10~14dp 卡片间距，长短不一；
 * 这里集中成常量，方便以后整页一起调。只用于「页面水平内边距 / 卡片间距 /
 * 卡片内容内边距」这三类，按钮高度、图标尺寸、行高等有意区分的数值不要套用。
 */

/** 二级页水平内边距：LazyColumn / 筛选行的左右留白。 */
val PagePad = 16.dp

/** 列表中相邻卡片之间的间距。 */
val CardGap = 12.dp

/** 卡片内容的标准内边距（四边）。 */
val CardPad = 12.dp

/** 卡片内容的水平内边距（左右），比上下略宽时用它。 */
val CardPadH = 14.dp

/*
 * 二级页 TopAppBar 副标题的统一规范（不需要 TextStyle 常量，写法固定）：
 *   Text(
 *       "<副标题>",
 *       style = MaterialTheme.typography.labelSmall,
 *       color = MaterialTheme.colorScheme.onSurfaceVariant,
 *       maxLines = 1,
 *   )
 * 说明：TextStyle 无法在编译期携带 MaterialTheme 的 color，做成常量反而要在调用处再 copy，
 * 所以只固定「labelSmall + onSurfaceVariant + maxLines=1」这一条写法规范。
 */
