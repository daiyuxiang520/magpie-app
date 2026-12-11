package com.usemagpie.app.ui.theme

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 纯界面层的偏好（与 core/Settings.kt 刻意分开，避免动业务配置的序列化）。
 * 目前只有一项：是否跟随系统动态取色（Material You，Android 12+）。
 */
object UiPrefs {

    private const val PREF = "magpie_ui"
    private const val KEY_DYNAMIC = "dynamic_color"

    private val _dynamic = MutableStateFlow(false)
    val dynamic: StateFlow<Boolean> = _dynamic.asStateFlow()

    @Volatile private var loaded = false

    private fun ensure(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            _dynamic.value = sp.getBoolean(KEY_DYNAMIC, false)
            loaded = true
        }
    }

    fun setDynamicColor(ctx: Context, on: Boolean) {
        ensure(ctx)
        ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DYNAMIC, on).apply()
        _dynamic.value = on
    }

    /** 供 MagpieTheme 的默认参数使用。 */
    @Composable
    fun dynamicColorEnabled(): Boolean {
        ensure(LocalContext.current)
        val v by dynamic.collectAsState()
        return v
    }
}
