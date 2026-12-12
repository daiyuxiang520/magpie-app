package com.usemagpie.app.core

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeParseException

/**
 * 额度历史（本地轻量日志）—— 给「额度趋势」用。
 *
 * 为什么单独存：面板的 `/api/usage/quotas` 只给当前读数，没有历史；而 usage.jsonl 只记请求，
 * 不记额度。想在额度页画「这个账号这周还剩多少」就必须自己按天留档。
 *
 * 存储：`filesDir/quota-history.jsonl`，一行一个「账号 × 窗口 × 天」的最新读数：
 * `{"d":"2026-12-12","p":"provider","u":"user","w":"窗口名","r":12.5}`
 *  - 同一天同一窗口只保留最后一次读数（读到新值时追加，读的时候按 key 取最新）；
 *  - 行数超过 [MAX_LINES] 时重写成最近 [KEEP_LINES] 行，避免无限增长；
 *  - 全部 IO 由调用方放在 IO 线程（[record] / [series] 自身不切线程）。
 *
 * 口径与 [QuotaWatcher] / 额度页一致：只统计「真实可用的百分比窗口」，
 * 排除 unlimited / text / 钱包余额 / aside / credits —— 否则会把「不限量」当成 100% 满格。
 */
object QuotaHistory {

    private const val FILE_NAME = "quota-history.jsonl"
    private const val MAX_LINES = 2000
    private const val KEEP_LINES = 1000

    /** 一天一行。 */
    @Serializable
    private data class Point(
        /** 日期 yyyy-MM-dd（本地时区）。 */
        val d: String = "",
        /** provider id。 */
        val p: String = "",
        /** 账号的不可逆指纹（[acctKey]），本地不落明文账号名。 */
        val u: String = "",
        /** 窗口名。 */
        val w: String = "",
        /** 剩余百分比 0-100。 */
        val r: Double = 0.0,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun file(ctx: Context): File = File(ctx.applicationContext.filesDir, FILE_NAME)

    /**
     * 记录一轮读数。无有效窗口的账号（不限量 / 只有钱包余额 / 读失败）跳过。
     * 调用方：QuotaWatcher.check（已读到的数据顺手落盘，不额外发请求）。
     */
    @Synchronized
    fun record(ctx: Context, quotas: List<QuotaApi.Quota>) {
        if (quotas.isEmpty()) return
        try {
            val today = LocalDate.now().toString()
            val sb = StringBuilder()
            for (q in quotas) {
                if (q.error.isNotBlank()) continue
                val windows = q.windows.filter { usable(it) }
                if (windows.isEmpty()) continue
                for (w in windows) {
                    val name = w.name.ifBlank { w.lane.ifBlank { "窗口" } }
                    val p = Point(d = today, p = q.provider, u = acctKey(q.user), w = name, r = w.remaining)
                    sb.append(json.encodeToString(Point.serializer(), p)).append('\n')
                }
            }
            if (sb.isEmpty()) return
            val f = file(ctx)
            f.appendText(sb.toString())
            trimIfNeeded(f)
        } catch (_: Exception) {
            // 历史只是锦上添花，写失败绝不影响主流程
        }
    }

    /**
     * 某账号近 [days] 天的「最紧张窗口剩余」序列，按日期升序。
     * 每天取该账号所有窗口里最小的 remaining（= 当天最危险的那个窗口）。
     * 无数据返回空列表（页面据此不画趋势）。
     */
    fun series(ctx: Context, provider: String, user: String, days: Int = 7): List<Pair<String, Double>> =
        seriesAll(ctx, days)["${provider}|${acctKey(user)}"].orEmpty()

    /**
     * 一次读全、按「provider|账号指纹」分好组的批量接口。
     * 额度页有几十个账号时，逐个调 [series] 会把同一个文件读几十遍（O(账号数) 次全量读），
     * 页面加载用这个即可。
     */
    @Synchronized
    fun seriesAll(ctx: Context, days: Int = 7): Map<String, List<Pair<String, Double>>> {
        val points = readAll(ctx)
        if (points.isEmpty()) return emptyMap()
        val from = LocalDate.now().minusDays((days - 1).toLong()).toString()
        // key -> (日期 -> 当天该账号最紧张的剩余)
        val byAcct = LinkedHashMap<String, LinkedHashMap<String, Double>>()
        for (p in points) {
            if (p.d < from) continue
            val k = "${p.p}|${p.u}"
            val days2 = byAcct.getOrPut(k) { LinkedHashMap() }
            val cur = days2[p.d]
            if (cur == null || p.r < cur) days2[p.d] = p.r
        }
        return byAcct.mapValues { (_, m) ->
            m.entries.sortedBy { it.key }.map { it.key to it.value }
        }
    }

    /** 账号指纹：本地只存哈希，不落明文邮箱/账号名。 */
    fun acctKey(user: String): String {
        if (user.isEmpty()) return ""
        return try {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            val d = md.digest(user.toByteArray(Charsets.UTF_8))
            d.joinToString("") { "%02x".format(it) }.take(16)
        } catch (_: Exception) {
            user.hashCode().toString(16)
        }
    }

    /** 账号的历史是否够画一条线（至少 2 天才有趋势意义）。 */
    fun hasTrend(ctx: Context, provider: String, user: String): Boolean =
        series(ctx, provider, user).size >= 2

    // ── 内部 ──

    private fun usable(w: QuotaApi.QuotaSpan): Boolean =
        !w.unlimited && !w.text && w.balance == null && !w.aside && !w.credits

    /** 读全部点；同一天同一窗口取最后一条（文件是追加写，后写的更新）。坏行跳过。 */
    private fun readAll(ctx: Context): List<Point> {
        val f = file(ctx)
        if (!f.exists()) return emptyList()
        val latest = LinkedHashMap<String, Point>() // d|p|u|w -> 最新
        try {
            f.bufferedReader().useLines { seq ->
                seq.forEach { line ->
                    if (line.isBlank()) return@forEach
                    val p = runCatching { json.decodeFromString(Point.serializer(), line) }.getOrNull() ?: return@forEach
                    if (p.d.isBlank()) return@forEach
                    latest["${p.d}|${p.p}|${p.u}|${p.w}"] = p
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        return latest.values.toList()
    }

    /** 超过上限时重写成最近 [KEEP_LINES] 行（先写 tmp 再 rename，避免写一半丢档）。 */
    private fun trimIfNeeded(f: File) {
        try {
            val lines = f.readLines()
            if (lines.size <= MAX_LINES) return
            val keep = lines.takeLast(KEEP_LINES)
            val tmp = File(f.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(keep.joinToString("\n", postfix = "\n"))
            if (!tmp.renameTo(f)) {
                f.writeText(keep.joinToString("\n", postfix = "\n"))
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    /** 日期字符串是否可解析（供调用方判断脏数据，目前内部未使用）。 */
    internal fun isDate(s: String): Boolean = try {
        LocalDate.parse(s); true
    } catch (_: DateTimeParseException) {
        false
    }
}