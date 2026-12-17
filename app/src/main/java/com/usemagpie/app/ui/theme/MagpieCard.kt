package com.usemagpie.app.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 全 App 统一的卡片圆角（16dp：比之前 18dp 略收紧，和按钮/输入框圆角更协调）。 */
val MagpieCardShape = RoundedCornerShape(16.dp)

/**
 * 统一的卡片外观：白底（深色下是近黑）+ 1dp 细边框。
 *
 * 原来各处直接 `Card(shape = ...)`，容器色取 M3 的 surfaceContainerLow，
 * 而主题里那几个 surfaceContainer 色没定义，落回了 Material3 基准调色板的
 * 蓝灰色 —— 压在白底上就是用户说的「下面灰色有点丑」。
 * 现在明暗两套主题都把容器色补成了中性色，这里再明确指定「surface + 边框」，
 * 让卡片看起来是浮起来的白卡，而不是一块灰。
 *
 * 层次：[elevation] 默认 0（保持纯描边卡片的干净观感）；需要进一步凸显时传入
 * 正数会额外叠一层阴影（用 Modifier.shadow，不走 M3 tonal tint，避免卡片被主色染成暖调）。
 */
@Composable
fun MagpieCard(
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surface,
    shape: Shape = MagpieCardShape,
    elevation: Dp = 0.dp,
    border: BorderStroke? = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.then(
            if (elevation > 0.dp) Modifier.shadow(elevation, shape, clip = false) else Modifier,
        ),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = container),
        border = border,
        content = content,
    )
}
