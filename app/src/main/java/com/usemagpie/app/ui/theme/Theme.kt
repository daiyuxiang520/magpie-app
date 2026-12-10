package com.usemagpie.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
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
    background = BgDark,
    onBackground = Color(0xFFE6E8EE),
    surface = SurfaceDark,
    onSurface = Color(0xFFE6E8EE),
    surfaceVariant = SurfaceDark2,
    onSurfaceVariant = Color(0xFFB4BCCB),
    outline = Color(0xFF3A4252),
    error = Color(0xFFFF6B6B),
)

private val LightColors = lightColorScheme(
    primary = GoldDark,
    onPrimary = Color.White,
    secondary = Color(0xFF2C6DB3),
    background = Color(0xFFF7F8FA),
    onBackground = Color(0xFF1A1D24),
    surface = Color.White,
    onSurface = Color(0xFF1A1D24),
    surfaceVariant = Color(0xFFEDEFF3),
    onSurfaceVariant = Color(0xFF4A5261),
    outline = Color(0xFFC9CFD9),
    error = Color(0xFFC62828),
)

@Composable
fun MagpieTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkColors else LightColors
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = Color.Transparent.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
        }
    }
    MaterialTheme(
        colorScheme = colors,
        typography = Typography(),
        content = content,
    )
}
