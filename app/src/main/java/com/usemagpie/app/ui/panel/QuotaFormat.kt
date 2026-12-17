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

/** 聚合错误卡里显示的账号名：provider + 打码账号。 */
internal fun displayName(q: QuotaApi.Quota): String {
    val who = q.alias.ifBlank { q.user }
    return if (who.isNotBlank()) "${q.name.ifBlank { q.provider }} ${maskAccount(who)}"
    else q.name.ifBlank { q.provider }.ifBlank { AppStrings.g(R.string.panel_quota_unknown_account).ifBlank { "未知账号" } }
}

/** 邮箱 / 账号名中间打码：abc***@x.com、zh***n。 */
internal fun maskAccount(raw: String): String {
    val t = raw.trim()
    if (t.isEmpty()) return ""
    val at = t.indexOf('@')
    if (at > 0) {
        val local = t.substring(0, at)
        val domain = t.substring(at) // 含 @
        val keep = if (local.length <= 2) 1 else 2
        return local.take(keep) + "***" + domain
    }
    if (t.length <= 2) return t.take(1) + "***"
    val keep = if (t.length <= 4) 1 else 2
    val suffix = if (t.length <= 4) "" else t.takeLast(1)
    return t.take(keep) + "***" + suffix
}

internal fun kindLabel(kind: String): String = when (kind.trim()) {
    "subscription" -> AppStrings.g(R.string.panel_quota_kind_subscription).ifBlank { "订阅" }
    "plan" -> AppStrings.g(R.string.panel_quota_kind_plan).ifBlank { "套餐" }
    "balance" -> AppStrings.g(R.string.panel_quota_kind_balance).ifBlank { "余额" }
    else -> kind.trim()
}

internal fun walletText(w: QuotaApi.QuotaSpan): String {
    if (w.balanceText.isNotBlank()) return w.balanceText
    w.balance?.let { b ->
        val unit = if (w.unit.isNotBlank()) " ${w.unit}" else ""
        return AppStrings.g(R.string.panel_quota_wallet_remaining, fmtNum(b), unit).ifBlank { "${fmtNum(b)}$unit 剩余" }
    }
    return w.display
}

internal fun fmtNum(v: Double): String {
    if (v == v.toLong().toDouble()) return v.toLong().toString()
    var s = "%.2f".format(Locale.US, v)
    s = s.trimEnd('0').trimEnd('.')
    return s
}

internal fun pct(v: Double): String {
    val r = Math.round(v * 10.0) / 10.0
    return if (r == r.toLong().toDouble()) "${r.toLong()}%" else "$r%"
}

internal fun absTime(i: Instant): String =
    DateTimeFormatter.ofPattern(AppStrings.g(R.string.panel_quota_date_pattern).ifBlank { "M月d日 HH:mm" }).withZone(ZoneId.systemDefault()).format(i)

internal fun resetText(i: Instant, now: Instant): String {
    val dur = Duration.between(now, i)
    val rel = when {
        dur.isNegative || dur.isZero -> AppStrings.g(R.string.panel_quota_reset_soon).ifBlank { "即将重置" }
        dur.toMinutes() < 60L -> AppStrings.g(R.string.panel_quota_reset_minutes, dur.toMinutes()).ifBlank { "${dur.toMinutes()} 分钟后重置" }
        dur.toHours() < 24L -> AppStrings.g(R.string.panel_quota_reset_hours, dur.toHours()).ifBlank { "${dur.toHours()} 小时后重置" }
        else -> AppStrings.g(R.string.panel_quota_reset_days, dur.toDays()).ifBlank { "${dur.toDays()} 天后重置" }
    }
    return "$rel · ${absTime(i)}"
}

// ───────── CSV 导出 ─────────

/** 文件名 quota-yyyyMMdd-HHmm.csv。 */
internal fun quotaCsvName(): String =
    "quota-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").format(java.time.LocalDateTime.now()) + ".csv"

/** CSV 字段转义：含逗号/引号/换行时用双引号包裹，内部 " 变 ""。 */
internal fun csvField(raw: String): String {
    val needs = raw.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
    return if (needs) "\"" + raw.replace("\"", "\"\"") + "\"" else raw
}

/**
 * 生成额度 CSV（含 UTF-8 BOM），返回 (文本, 数据行数)。
 * 列：provider,name,user(打码),kind,plan,window,usedPct,remainingPct,amount,limit,unit,resetsAt,error
 * 每个窗口一行；没有窗口的账号也写一行（window 及其余窗口字段留空，仍带 error）。
 */
internal fun buildQuotaCsv(list: List<QuotaApi.Quota>): Pair<String, Int> {
    val header = listOf(
        "provider", "name", "user", "kind", "plan", "window",
        "usedPct", "remainingPct", "amount", "limit", "unit", "resetsAt", "error",
    )
    val sb = StringBuilder()
    sb.append('\uFEFF')
    sb.append(header.joinToString(","))
    sb.append("\r\n")
    var rows = 0
    for (q in list) {
        val userMasked = maskAccount(q.alias.ifBlank { q.user })
        val base = listOf(q.provider, q.name, userMasked, q.kind, q.plan)
        if (q.windows.isEmpty()) {
            val fields = base + listOf("", "", "", "", "", "", "", q.error)
            sb.append(fields.joinToString(",") { csvField(it) }).append("\r\n")
            rows++
        } else {
            for (w in q.windows) {
                val fields = base + listOf(
                    w.name.ifBlank { w.lane.ifBlank { "" } },
                    fmtNum(w.used),
                    fmtNum(w.remaining),
                    fmtNum(w.amount),
                    fmtNum(w.limit),
                    w.unit,
                    w.resetsAt ?: "",
                    q.error,
                )
                sb.append(fields.joinToString(",") { csvField(it) }).append("\r\n")
                rows++
            }
        }
    }
    return sb.toString() to rows
}
