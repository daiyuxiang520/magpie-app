package com.usemagpie.app.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val Gold = Color(0xFFF5C542)
private val GoldDark = Color(0xFFD4A72C)
private val BgDark = Color(0xFF12151B)
private val SurfaceDark = Color(0xFF1B1F27)
private val SurfaceDark2 = Color(0xFF232833)

private val DarkColors = darkColorScheme(
    primary = Gold,
    onPrimary = Color(0xFF1B1F27),
    primaryContainer = GoldDark,
    onPrimaryContainer = Color(0xFF1B1F27),
    secondary = Color(0xFF9ECBFF),
    onSecondary = Color(0xFF0B1A2A),
    secondaryContainer = Color(0xFF25384D),
    onSecondaryContainer = Color(0xFFCFE6FF),
    tertiary = Color(0xFF9FE8C0),
    background = BgDark,
    onBackground = Color(0xFFE6E8EE),
    surface = SurfaceDark,
    onSurface = Color(0xFFE6E8EE),
    surfaceVariant = SurfaceDark2,
    // 深色下发闷多来自次要文字偏灰、描边几乎看不见：这里把次要文字提亮、描边加一点点。
    onSurfaceVariant = Color(0xFFC3CAD7),
    // 补齐 M3 的全部容器色：原来只定义了 Highest，Card 默认取 surfaceContainerLow
    // 会落回 Material3 基准调色板的紫灰，深色下偏冷、浅色下就是那个发闷的蓝灰。
    surfaceDim = BgDark,
    surfaceBright = Color(0xFF2A303C),
    surfaceContainerLowest = Color(0xFF0E1116),
    surfaceContainerLow = SurfaceDark,
    surfaceContainer = SurfaceDark2,
    surfaceContainerHigh = Color(0xFF2A303C),
    surfaceContainerHighest = Color(0xFF2C3341),
    outline = Color(0xFF454E60),
    outlineVariant = Color(0xFF333B4A),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2A0F10),
    errorContainer = Color(0xFF3A1E20),
    onErrorContainer = Color(0xFFFFC9C6),
)

private val LightColors = lightColorScheme(
    primary = GoldDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFF2C9),
    onPrimaryContainer = Color(0xFF3A2C00),
    secondary = Color(0xFF2C6DB3),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE9F8),
    onSecondaryContainer = Color(0xFF102A42),
    background = Color(0xFFF7F8FA),
    onBackground = Color(0xFF1A1D24),
    surface = Color.White,
    onSurface = Color(0xFF1A1D24),
    surfaceVariant = Color(0xFFEDEFF3),
    onSurfaceVariant = Color(0xFF4A5261),
    // 同深色：补齐容器色，浅色主题下卡片要「白底 + 细边框」，不要 M3 默认的蓝灰块
    surfaceDim = Color(0xFFE9ECF1),
    surfaceBright = Color.White,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFFAFBFC),
    surfaceContainerHigh = Color(0xFFF4F6F9),
    surfaceContainerHighest = Color(0xFFE4E8EF),
    outline = Color(0xFFC9CFD9),
    outlineVariant = Color(0xFFE0E4EA),
    error = Color(0xFFC62828),
    errorContainer = Color(0xFFFDE7E7),
    onErrorContainer = Color(0xFF5F1412),
)

/**
 * 语义色：绿＝正常、琥珀＝需要注意。之前 HomeScreen / SettingsScreen 各自写死
 * Color(0xFF2E7D32)，在深色背景上对比度不足（约 2.4:1），这里按明暗主题各给一套。
 */
data class StatusColors(
    val success: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

private val DarkStatus = StatusColors(
    success = Color(0xFF6BD68B),
    successContainer = Color(0xFF15301F),
    onSuccessContainer = Color(0xFFB7F0C7),
    warning = Color(0xFFFFB74D),
    warningContainer = Color(0xFF35260F),
    onWarningContainer = Color(0xFFFFDFAC),
)

private val LightStatus = StatusColors(
    success = Color(0xFF2E7D32),
    successContainer = Color(0xFFE8F5E9),
    onSuccessContainer = Color(0xFF1B4D1F),
    warning = Color(0xFFEF6C00),
    warningContainer = Color(0xFFFFF3E0),
    onWarningContainer = Color(0xFF62380A),
)

private val LocalStatusColors = staticCompositionLocalOf { LightStatus }

/** 用法：`MagpieStatus.success` */
val MagpieStatus: StatusColors
    @Composable @ReadOnlyComposable get() = LocalStatusColors.current

/**
 * 全站数字改用等宽数字（tabular figures）：运行时长 / token 数 / 计数每 2.5 秒刷新时
 * 字宽不再变化，避免整行抖动；CJK 与英文正文观感不变（tnum 只影响数字字形宽度）。
 */
private fun Typography.tabular(): Typography = copy(
    displayLarge = displayLarge.copy(fontFeatureSettings = "tnum"),
    displayMedium = displayMedium.copy(fontFeatureSettings = "tnum"),
    displaySmall = displaySmall.copy(fontFeatureSettings = "tnum"),
    headlineLarge = headlineLarge.copy(fontFeatureSettings = "tnum"),
    headlineMedium = headlineMedium.copy(fontFeatureSettings = "tnum"),
    headlineSmall = headlineSmall.copy(fontFeatureSettings = "tnum"),
    titleLarge = titleLarge.copy(fontFeatureSettings = "tnum"),
    titleMedium = titleMedium.copy(fontFeatureSettings = "tnum"),
    titleSmall = titleSmall.copy(fontFeatureSettings = "tnum"),
    bodyLarge = bodyLarge.copy(fontFeatureSettings = "tnum"),
    bodyMedium = bodyMedium.copy(fontFeatureSettings = "tnum"),
    bodySmall = bodySmall.copy(fontFeatureSettings = "tnum"),
    labelLarge = labelLarge.copy(fontFeatureSettings = "tnum"),
    labelMedium = labelMedium.copy(fontFeatureSettings = "tnum"),
    labelSmall = labelSmall.copy(fontFeatureSettings = "tnum"),
)

/**
 * 统一形状：与 DesignTokens 的圆角刻度一一对应（M3 组件的默认圆角也一并统一）。
 * 卡片大圆角、内嵌中圆角、控件小圆角、标签极小圆角。
 */
private val MagpieShapes = Shapes(
    extraSmall = RoundedCornerShape(DesignTokens.RadiusTag),
    small = RoundedCornerShape(DesignTokens.RadiusControl),
    medium = RoundedCornerShape(DesignTokens.RadiusInset),
    large = RoundedCornerShape(DesignTokens.RadiusCard),
    extraLarge = RoundedCornerShape(DesignTokens.RadiusCard),
)

/**
 * 统一的排版层级：字号一律取 DesignTokens 的刻度（TypeTitleLarge…TypeCaption），
 * 字重统一标题 SemiBold、正文常规、label Medium；最后再套 [tabular] 让所有数字保持等宽。
 */
private val MagpieTypography: Typography = Typography().let { t ->
    t.copy(
        headlineSmall = t.headlineSmall.copy(fontSize = DesignTokens.TypeTitleLarge, fontWeight = FontWeight.SemiBold),
        titleLarge = t.titleLarge.copy(fontSize = DesignTokens.TypeTitleLarge, fontWeight = FontWeight.SemiBold),
        titleMedium = t.titleMedium.copy(fontSize = DesignTokens.TypeTitle, fontWeight = FontWeight.SemiBold),
        titleSmall = t.titleSmall.copy(fontSize = DesignTokens.TypeBodyEmphasis, fontWeight = FontWeight.Medium),
        bodyLarge = t.bodyLarge.copy(fontSize = DesignTokens.TypeBodyEmphasis),
        bodyMedium = t.bodyMedium.copy(fontSize = DesignTokens.TypeBody),
        bodySmall = t.bodySmall.copy(fontSize = DesignTokens.TypeBodySmall),
        labelLarge = t.labelLarge.copy(fontSize = DesignTokens.TypeLabel, fontWeight = FontWeight.SemiBold),
        labelMedium = t.labelMedium.copy(fontSize = DesignTokens.TypeLabel, fontWeight = FontWeight.Medium),
        labelSmall = t.labelSmall.copy(fontSize = DesignTokens.TypeCaption, fontWeight = FontWeight.Medium),
    )
}.tabular()

@Composable
fun MagpieTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = UiPrefs.dynamicColorEnabled(),
    content: @Composable () -> Unit,
) {
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    val status = if (darkTheme) DarkStatus else LightStatus
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = Color.Transparent.toArgb()
            window.navigationBarColor = Color.Transparent.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = !darkTheme
        }
    }
    CompositionLocalProvider(LocalStatusColors provides status) {
        MaterialTheme(
            colorScheme = colors,
            typography = MagpieTypography,
            shapes = MagpieShapes,
            content = content,
        )
    }
}
