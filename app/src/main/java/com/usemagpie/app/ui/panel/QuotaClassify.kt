package com.usemagpie.app.ui.panel

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.QuotaApi
import com.usemagpie.app.core.QuotaHistory
import com.usemagpie.app.core.Settings
import com.usemagpie.app.ui.theme.MagpieCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class Signal { OK, WARN, BAD }

/**
 * 临时性错误：插件运行时还没就绪（如 WorkBuddy 的 "Bun runtime not ready: downloading Bun"）。
 * 这类不是账号真的读失败，只是面板插件还在加载，不该标红、不该计入「读取失败」。
 */
internal fun isTransientError(error: String): Boolean {
    if (error.isBlank()) return false
    val e = error.lowercase(Locale.ROOT)
    return e.contains("bun runtime not ready") ||
        e.contains("downloading bun") ||
        e.contains("plugins run once it is done") ||
        // bun 运行时可执行文件问题（轻量包去掉 libmagpiebun.so 后，magpie 从 cache 里
        // fork/exec 会失败）：这是插件运行时不可用，不是账号额度真的读失败。
        (e.contains("fork/exec") && e.contains("bun")) ||
        e.contains("magpie-bun:") ||
        (e.contains("bun/1.") && e.contains("no such file"))
}

/**
 * 「这个 key 本身不限量 / 中转站不返回余额」是配置提示，不是读取失败。
 * 典型：this key has no quota of its own (unlimited), so the relay tells it no balance...
 */
internal fun isNoQuotaInfo(lower: String): Boolean =
    lower.contains("no quota of its own") ||
        lower.contains("relay tells it no balance") ||
        lower.contains("has no quota") && lower.contains("unlimited")

/** 聚合卡标题/徽章文案：区分「无余额信息」与「读取失败」。 */
internal fun errorLabel(errorText: String): String =
    if (isNoQuotaInfo(errorText.lowercase(Locale.ROOT))) AppStrings.g(R.string.panel_quota_no_balance_info).ifBlank { "无余额信息" } else AppStrings.g(R.string.panel_read_failed).ifBlank { "读取失败" }

/**
 * 所有「需要以聚合卡展示」的账号：真正读失败 + 无余额信息提示。
 * （插件加载中 transient 单独按普通账号卡灰色展示，不聚合。）
 */
internal fun needsGroupCard(q: QuotaApi.Quota): Boolean =
    isRealError(q) || isNoQuotaInfo(q.error.lowercase(Locale.ROOT))

/** 真正的读取失败：error 非空且不是临时加载提示。 */
internal fun isRealError(q: QuotaApi.Quota): Boolean =
    q.error.isNotBlank() && !isTransientError(q.error) && !isNoQuotaInfo(q.error.lowercase(Locale.ROOT))

/**
 * 排序分组：数字越小越靠前。
 *  0 = 快用完/已用完（有真实数据，最需要看）
 *  1 = 正常（有真实数据）
 *  2 = 插件加载中（临时提示，无数据但会恢复）
 *  3 = 读取失败（无数据，排最后，不再霸屏）
 */
internal fun rankOf(q: QuotaApi.Quota, pct: Int): Int = when {
    isRealError(q) -> 3 // 真正读失败，排最后
    isNoQuotaInfo(q.error.lowercase(Locale.ROOT)) -> 2 // 无余额信息（配置提示），倒数第二
    q.error.isNotBlank() && isTransientError(q.error) -> 2 // 插件加载中
    accountSignal(q, pct) == Signal.WARN || accountSignal(q, pct) == Signal.BAD -> 0
    else -> 1
}

/**
 * 顶部计数：正常 / 紧张 / 失败 / 无信息。
 * 「无信息」= 有 error 但不是真失败（无余额信息、插件加载中）——这些确实拿不到数据，
 * 归进「正常」会误导（用户看到 9 正常，其实 8 个没数据）。
 */
internal data class Counts(val ok: Int, val warn: Int, val failed: Int, val info: Int)

internal fun countsOf(list: List<QuotaApi.Quota>, pct: Int): Counts {
    var ok = 0; var warn = 0; var failed = 0; var info = 0
    list.forEach { q ->
        when {
            isRealError(q) -> failed++
            q.error.isNotBlank() -> info++ // transient / noQuotaInfo
            accountSignal(q, pct) == Signal.WARN -> warn++
            accountSignal(q, pct) == Signal.BAD -> warn++ // 已用完也算需关注
            else -> ok++
        }
    }
    return Counts(ok, warn, failed, info)
}

/** 顶部副标题：0 的档位不占地方，小屏也不会被截断。 */
internal fun countsLine(total: Int, c: Counts): String {
    val parts = ArrayList<String>(5)
    parts.add(AppStrings.g(R.string.panel_quota_counts_total, total).ifBlank { "$total 账号" })
    parts.add(AppStrings.g(R.string.panel_quota_counts_ok, c.ok).ifBlank { "${c.ok} 正常" })
    if (c.warn > 0) parts.add(AppStrings.g(R.string.panel_quota_counts_warn, c.warn).ifBlank { "${c.warn} 紧张" })
    if (c.failed > 0) parts.add(AppStrings.g(R.string.panel_quota_counts_failed, c.failed).ifBlank { "${c.failed} 失败" })
    if (c.info > 0) parts.add(AppStrings.g(R.string.panel_quota_counts_info, c.info).ifBlank { "${c.info} 无信息" })
    return parts.joinToString(" · ")
}

/**
 * 账号的「最紧张」剩余百分比：只统计与 QuotaWatcher.isLow 相同口径的窗口
 * （排除 unlimited / text / 钱包余额 balance!=null / aside / credits），取最小 remaining；无合格窗口=100。
 */
internal fun tightestRemaining(q: QuotaApi.Quota): Double {
    val vals = q.windows.filter { w ->
        !w.unlimited && !w.text && w.balance == null && !w.aside && !w.credits
    }.map { it.remaining }
    if (vals.isEmpty()) return 100.0
    return vals.minOrNull() ?: 100.0
}

/** 账号状态：error→红；基本用尽(<=1%)→红；<= 预警阈值(quotaAlertPct，默认 10)→橙；否则正常。与 QuotaWatcher 口径一致。 */
internal fun accountSignal(q: QuotaApi.Quota, pct: Int): Signal {
    // 只有真正读失败才算 BAD；Bun 加载中的临时提示按无窗口数据（=OK）处理，
    // 不污染「快用完」筛选与计数。
    if (isRealError(q)) return Signal.BAD
    val rem = tightestRemaining(q)
    return when {
        rem <= 1.0 -> Signal.BAD
        rem <= pct.toDouble() -> Signal.WARN
        else -> Signal.OK
    }
}

/**
 * 错误聚合的 key：去掉动态数字（如 bun 报错里的 "(10s so far)" 每次都不同），
 * 否则同样的错误因为计时数字不一致聚不到一起，出现好几张一样的卡。
 */
internal fun errorKey(error: String): String {
    val trimmed = error.trim().lowercase(Locale.ROOT)
    // 把 "(10s so far)"、"(30s so far)" 之类统一成 "(ns so far)"
    return Regex("\\(\\d+\\s*s\\s+so far\\)").replace(trimmed, "(ns so far)")
        // 时长一律折成同一个记号：原来保留了单位，导致 "1200ms" 与 "30s"
        // 归并不到一起 —— 同类超时会被拆成两张卡。这里连单位一起去掉。
        .replace(Regex("\\d+\\s*(?:ms|s|min|minutes?|seconds?)\\b"), "n")
}

/** 当前 APK 是否带 Bun 插件运行时（轻量包为 false）。 */
internal fun hasBunRuntime(ctx: android.content.Context): Boolean =
    runCatching {
        java.io.File(ctx.applicationInfo.nativeLibraryDir, "libmagpiebun.so").exists()
    }.getOrDefault(true)

/** 趋势数据 key：provider|账号指纹，与 QuotaHistory.seriesAll 的分组键一致。 */
internal fun trendKey(q: QuotaApi.Quota): String =
    "${q.provider}|${QuotaHistory.acctKey(q.user)}"
