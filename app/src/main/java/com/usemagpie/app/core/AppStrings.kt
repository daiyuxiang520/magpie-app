package com.usemagpie.app.core

import android.content.Context
import androidx.annotation.StringRes

/**
 * 非 @Composable 作用域取字符串的统一入口（i18n 收尾用）。
 *
 * 为什么需要：Compose 的 stringResource 只能在 @Composable 里用；而 snackbar/Toast 回调、
 * 纯格式化函数（时长/脚注/枚举 label）、ViewModel 里无法用。这里用 ApplicationContext 做
 * 兜底，让这些地方也能按当前语言取串（App.onCreate 里 init 一次即可）。
 */
object AppStrings {
    @Volatile
    private var app: Context? = null

    fun init(ctx: Context) {
        app = ctx.applicationContext
    }

    /** 取串；[args] 为空走无参重载，否则按格式串填充。未 init 时回退空串（不崩）。 */
    fun g(@StringRes id: Int, vararg args: Any): String {
        val c = app ?: return ""
        return if (args.isEmpty()) c.getString(id) else c.getString(id, *args)
    }
}
