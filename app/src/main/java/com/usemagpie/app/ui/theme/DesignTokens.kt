package com.usemagpie.app.ui.theme

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 统一设计语言（Design Tokens）。
 *
 * 为什么需要它：界面要「统一」，靠的不是每个页面各自拍脑袋写数值，而是一套被所有页面
 * 引用的单一来源。改一处，全 App 跟着变；新页面照着取，天然不会跑偏。
 *
 * 只固化**节奏与层级**（间距、圆角、字号、高度、动效时长）；颜色一律走
 * [androidx.compose.material3.MaterialTheme.colorScheme]（深浅色 + 动态取色），
 * 这样换主题/跟随系统时整套界面自动适配，不用改任何数值。
 *
 * 原则：克制、留白、层级清晰。不要为了「花哨」把圆角、间距、阴影做满。
 */
object DesignTokens {

    /** ── 圆角：越小越正式，越大越柔和。卡片用大圆角，按钮/输入用中等。 ── */
    /** 卡片外层。 */
    val RadiusCard = 18.dp
    /** 卡片内嵌元素（次级卡片、内联块）。 */
    val RadiusInset = 12.dp
    /** 按钮、输入框、开关等交互控件。 */
    val RadiusControl = 10.dp
    /** 标签/徽章/小元素。 */
    val RadiusTag = 6.dp
    /** 进度条、细线元素。 */
    val RadiusThin = 3.dp

    /** ── 间距：页面水平留白、卡片间距、行内间距，全部集中于此。 ── */
    /** 页面左右留白（沿用 PagePad，这里给出语义别名，避免各处硬编码）。 */
    val PageSide = 16.dp
    /** 卡片之间的垂直间距（沿用 CardGap 语义）。 */
    val CardStack = 12.dp
    /** 卡片内容内边距（沿用 CardPad 语义）。 */
    val CardInside = 12.dp
    /** 卡片内容水平内边距。 */
    val CardInsideH = 14.dp
    /** 卡片内元素之间的标准行距。 */
    val RowGap = 8.dp
    /** 紧凑行距（标签、副标题这种小元素）。 */
    val RowGapTight = 4.dp

    /** ── 字号体系：只允许这几个层级，禁止页面里随手写死 sp。 ── */
    /** 大标题。 */
    val TypeTitleLarge = 20.sp
    /** 区块标题。 */
    val TypeTitle = 16.sp
    /** 强调正文/关键数字。 */
    val TypeBodyEmphasis = 15.sp
    /** 正文。 */
    val TypeBody = 14.sp
    /** 次要正文/说明。 */
    val TypeBodySmall = 13.sp
    /** 标签、副标题、辅助说明。 */
    val TypeLabel = 12.sp
    /** 极小的角标/辅助。 */
    val TypeCaption = 11.sp

    /** ── 控件高度：保证点击热区够大，同时不显得笨重。 ── */
    /** 按钮主高度。 */
    val ControlHeight = 44.dp
    /** 次级按钮/输入框高度。 */
    val ControlHeightSmall = 40.dp
    /** 列表行/卡片最小触达高度。 */
    val RowMinHeight = 48.dp
    /** 图标默认尺寸。 */
    val IconDefault = 20.dp
    /** 大图标（区块头、主视觉）。 */
    val IconLarge = 28.dp
    /** 小图标（标签、徽章内）。 */
    val IconSmall = 16.dp

    /** ── 阴影/层级：克制，用边线 + 轻投影表达层级，不堆大阴影。 ── */
    /** 卡片默认：1dp 描边（见 MagpieCard），本级仅作语义占位。 */
    val ElevationCard = 0.dp
    /** 浮层（弹层、底部 sheet）才用投影。 */
    val ElevationOverlay = 12.dp

    /** ── 动效：统一时长，缓动交给 Material，不要每处自造曲线。 ── */
    /** 进入/淡出。 */
    val MotionShort = 160
    /** 展开/收起。 */
    val MotionNormal = 220
    /** 需要交代路径变化的动画才用长档。 */
    val MotionLong = 320
}

/** 便捷别名：页面里写 `using DesignTokens.RadiusCard` 较长，允许直接用这两个导入。 */
val DsRadiusCard = DesignTokens.RadiusCard
val DsRadiusControl = DesignTokens.RadiusControl
val DsCardStack = DesignTokens.CardStack
val DsCardInside = DesignTokens.CardInside
val DsRowGap = DesignTokens.RowGap
