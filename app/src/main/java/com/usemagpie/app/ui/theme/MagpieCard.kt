package com.usemagpie.app.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 全 App 统一的卡片圆角。 */
val MagpieCardShape = RoundedCornerShape(18.dp)

/**
 * 统一的卡片外观：白底（深色下是近黑）+ 1dp 细边框。
 *
 * 原来各处直接 `Card(shape = ...)`，容器色取 M3 的 surfaceContainerLow，
 * 而主题里那几个 surfaceContainer 色没定义，落回了 Material3 基准调色板的
 * 蓝灰色 —— 压在白底上就是用户说的「下面灰色有点丑」。
 * 现在明暗两套主题都把容器色补成了中性色，这里再明确指定「surface + 边框」，
 * 让卡片看起来是浮起来的白卡，而不是一块灰。
 */
@Composable
fun MagpieCard(
    modifier: Modifier = Modifier,
    container: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier,
        shape = MagpieCardShape,
        colors = CardDefaults.cardColors(containerColor = container),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        content = content,
    )
}
