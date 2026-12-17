package com.usemagpie.app.ui.theme

import androidx.compose.ui.unit.Dp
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

/** 二级页顶部/底部垂直内边距。 */
val PagePadV = 16.dp

/** 列表中相邻卡片之间的间距。 */
val CardGap = 12.dp

/** 卡片内容的标准内边距（四边）。 */
val CardPad = 12.dp

/** 卡片内容的水平内边距（左右），比上下略宽时用它。 */
val CardPadH = 14.dp

/* ---------------------------------------------------------------------------
 * 4/8 基准间距刻度：新写布局优先从这套里取值，避免再出现 7/10/13/14 dp 混用。
 * 4 -> 8 -> 12 -> 16 -> 24 -> 32 是常用的六档。
 * ------------------------------------------------------------------------- */
val SpaceXXS = 4.dp
val SpaceXS = 8.dp
val SpaceS = 12.dp
val SpaceM = 16.dp
val SpaceL = 24.dp
val SpaceXL = 32.dp

/* ---------------------------------------------------------------------------
 * 轻量响应式断点（Material 3 window size class 的简化三档），供后续平板/折叠双栏用。
 * 使用方式（在屏幕内，不改动现有页面）：
 *   BoxWithConstraints { val cls = windowWidthClass(maxWidth); if (cls != WindowWidthClass.Compact) { ... } }
 * 宽屏阅读时给内容套 [ContentMaxWidth] 居中，避免一行拉得过长。
 * ------------------------------------------------------------------------- */
val WindowWidthCompactMax = 600.dp
val WindowWidthMediumMax = 840.dp

/** 宽屏下正文/列表的建议最大宽度（居中显示，保证可读行长）。 */
val ContentMaxWidth = 720.dp

enum class WindowWidthClass { Compact, Medium, Expanded }

/** 纯函数断点判断，不依赖 Composition，任何地方都能用。 */
fun windowWidthClass(width: Dp): WindowWidthClass = when {
    width < WindowWidthCompactMax -> WindowWidthClass.Compact
    width < WindowWidthMediumMax -> WindowWidthClass.Medium
    else -> WindowWidthClass.Expanded
}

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
