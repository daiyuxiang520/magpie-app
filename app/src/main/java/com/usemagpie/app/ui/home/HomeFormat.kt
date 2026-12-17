package com.usemagpie.app.ui.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings

/** 首页用到的纯格式化/剪贴板小工具，与 Compose 无关，单独放一处便于复用。 */
internal fun fmtSize(b: Long): String = when {
    b >= 1024L * 1024 * 1024 -> "%.1f GB".format(b / 1024.0 / 1024 / 1024)
    b >= 1024L * 1024 -> "%.1f MB".format(b / 1024.0 / 1024)
    b >= 1024L -> "%.0f KB".format(b / 1024.0)
    else -> "$b B"
}

internal fun fmtUptime(ms: Long): String {
    if (ms <= 0) return AppStrings.g(R.string.home_duration_just_now)
    val s = ms / 1000
    val d = s / 86400
    val h = (s % 86400) / 3600
    val m = (s % 3600) / 60
    return when {
        d > 0 -> AppStrings.g(R.string.home_duration_days_hours, d, h)
        h > 0 -> AppStrings.g(R.string.home_duration_hours_minutes, h, m)
        m > 0 -> AppStrings.g(R.string.home_duration_minutes_seconds, m, s % 60)
        else -> AppStrings.g(R.string.home_duration_seconds, s)
    }
}

/** 指标格子里用的紧凑写法：窄屏 150dp 放得下，不换行。 */
internal fun fmtUptimeShort(ms: Long): String {
    if (ms <= 0) return "—"
    val s = ms / 1000
    val d = s / 86400
    val h = (s % 86400) / 3600
    val m = (s % 3600) / 60
    return when {
        d > 0 -> AppStrings.g(R.string.home_duration_short_days_hours, d, h)
        h > 0 -> AppStrings.g(R.string.home_duration_short_hours_minutes, h, m)
        m > 0 -> AppStrings.g(R.string.home_duration_short_minutes_seconds, m, s % 60)
        else -> AppStrings.g(R.string.home_duration_short_seconds, s)
    }
}

internal fun mask(k: String): String =
    if (k.length <= 12) "•".repeat(k.length)
    else k.take(11) + "•".repeat(16) + k.takeLast(4)

internal fun copy(ctx: Context, label: String, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
