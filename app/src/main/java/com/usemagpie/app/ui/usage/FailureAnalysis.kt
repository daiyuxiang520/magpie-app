package com.usemagpie.app.ui.usage

import androidx.annotation.StringRes
import com.usemagpie.app.R

/** 一类失败（按状态码归类后的汇总）。 */
data class FailCause(
    val status: Int,
    val count: Int,
    @StringRes val title: Int,
    @StringRes val hint: Int,
)

/** 把状态码归到「同类桶」，方便 502/503/504 合并统计。 */
fun failureBucket(status: Int): Int = when (status) {
    499 -> 499
    in 502..504 -> 500
    400, 422 -> 400
    429 -> 429
    401, 403 -> 401
    else -> 0
}

/**
 * 按状态码归类最近失败（纯函数，便于单测）。
 * 返回按出现次数从多到少排序；空列表返回空。
 */
fun analyzeFailures(rows: List<FailRow>): List<FailCause> {
    if (rows.isEmpty()) return emptyList()
    val counts = rows.groupingBy { failureBucket(it.status) }.eachCount()
    return counts.entries
        // 次数相同的桶按 status 升序固定，保证失败分析卡片的排列稳定、可复现
        .sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })
        .map { (bucket, n) ->
            val title: Int
            val hint: Int
            when (bucket) {
                499 -> { title = R.string.usage_fail_499_title; hint = R.string.usage_fail_499_hint }
                500 -> { title = R.string.usage_fail_5xx_title; hint = R.string.usage_fail_5xx_hint }
                400 -> { title = R.string.usage_fail_400_title; hint = R.string.usage_fail_400_hint }
                429 -> { title = R.string.usage_fail_429_title; hint = R.string.usage_fail_429_hint }
                401 -> { title = R.string.usage_fail_401_title; hint = R.string.usage_fail_401_hint }
                else -> { title = R.string.usage_fail_other_title; hint = R.string.usage_fail_other_hint }
            }
            FailCause(status = bucket, count = n, title = title, hint = hint)
        }
}
