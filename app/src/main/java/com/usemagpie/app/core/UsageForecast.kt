package com.usemagpie.app.core

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * usage.jsonl 的「用量预测」聚合 —— 供 [com.usemagpie.app.ui.panel.PanelForecastScreen] 使用。
 *
 * 设计要点：
 *  - **流式按行读**：文件可能几十 MB，绝不整体 decode 成 List。用 bufferedReader().useLines
 *    逐行解析，只保留最近 31 天窗口内的「按天请求/成功」计数（最多 31 个 slot），内存恒定。
 *  - **时间容错**：t 是 RFC3339 字符串，解析失败的行直接跳过，绝不抛异常。
 *  - **口径**（详见页面底部说明）：
 *      今日速率 = 今日请求 ÷ 今日已过小时（不足 0.5 小时按 0.5 算，避免凌晨爆炸）；
 *      近 7 天日均 = 最近 7 天请求，今天按已过时长折算成整天后再平均；
 *      本月预计 = 近 7 天日均 × 本月天数（数据不足 2 天时退回「今日累计 + 今日速率 × 本月剩余小时」）；±25% 区间；
 *      距每日上限 = max(0, dailyReqLimit − 今日请求)，小时 = 剩余 ÷ 今日速率。
 *  - 只按请求数估算，不含价格。
 */
object UsageForecast {

    /** 近 7 天里的一天：label 为 `MM-dd`，req 为当天请求数。 */
    data class Bucket(val label: String, val req: Long)

    data class Forecast(
        val todayReq: Long,
        val todayOk: Long,
        val todayFail: Long,
        /** 今日从 0 点到 now 的时长（小时）。 */
        val elapsedHours: Double,
        /** todayReq / elapsedHours（elapsedHours 太小时用 0.5 下限）。 */
        val perHour: Double,
        /** 近 7 天日均（今天按已过时长折算）。 */
        val perDay7: Double,
        /** 本月预计请求。 */
        val monthProjected: Long,
        val monthProjectedLow: Long,
        val monthProjectedHigh: Long,
        /** = Settings.dailyReqLimit，0 表示未启用。 */
        val dailyLimit: Int,
        /** max(0, limit - todayReq)；limit=0 时 = -1（未设）。 */
        val remainToday: Long,
        /** remainToday / perHour；未知 = -1。 */
        val hoursToLimit: Double,
        val days7: List<Bucket>,
        /** 实际有数据的最近天数（近 7 天里 req>0 的天数）。 */
        val sampleDays: Int,
    )

    @Serializable
    private data class Row(
        val t: String = "",
        val status: Int = 0,
        val ms: Long = 0,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 统计窗口：最近 31 天（含今天）。 */
    private const val WINDOW_DAYS = 31

    /** 柱状图窗口：近 7 天（含今天）。 */
    private const val CHART_DAYS = 7

    private val LABEL_FMT = DateTimeFormatter.ofPattern("MM-dd")
    private val PLAIN_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

    // 单槽缓存：同一份 usage.jsonl（路径+长度+mtime）在同一天里重复进预测页时，不用重复全量扫。
    // 有界：只留 1 份 dayAgg（最多 31 个 day slot），文件一变（sig 变）自然失效。
    private val cacheLock = Any()
    private var cacheSig: String? = null
    private var cacheDayAgg: HashMap<LocalDate, LongArray>? = null

    /**
     * 计算用量预测。默认用当前系统时钟；测试可传入 [nowMillis] 固定「现在」。
     * 同步阻塞（会读文件），调用方应放在 Dispatchers.IO。
     */
    fun compute(ctx: Context, nowMillis: Long = System.currentTimeMillis()): Forecast {
        val zone = ZoneId.systemDefault()
        val nowInstant = Instant.ofEpochMilli(nowMillis)
        val nowZ = nowInstant.atZone(zone)
        val today = nowZ.toLocalDate()
        val from = today.minusDays((WINDOW_DAYS - 1).toLong())   // 31 天窗口起点（含）
        val from7 = today.minusDays((CHART_DAYS - 1).toLong())   // 7 天窗口起点（含）

        // 按天聚合：key=日期，value=[req, ok]。窗口内存活条目 <= 31 个。
        // 单槽缓存命中时直接复用；否则扫一遍并缓存（sig = 路径+长度+mtime+今天，文件变即失效）。
        val f = GatewayManager.get(ctx).usageFile()
        val sig = if (f.exists()) "${f.absolutePath}|${f.length()}|${f.lastModified()}|$today" else ""
        val cached: HashMap<LocalDate, LongArray>? = if (sig.isNotEmpty()) {
            synchronized(cacheLock) { if (cacheSig == sig) cacheDayAgg else null }
        } else null
        val dayAgg: HashMap<LocalDate, LongArray> = cached ?: scanDayAgg(f, zone, from, today).also { fresh ->
            if (sig.isNotEmpty()) synchronized(cacheLock) { cacheSig = sig; cacheDayAgg = fresh }
        }

        val todayArr = dayAgg[today]
        val todayReq = todayArr?.get(0) ?: 0L
        val todayOk = todayArr?.get(1) ?: 0L
        val todayFail = todayReq - todayOk

        // 今日已过时长（小时）
        val secOfDay = nowZ.toLocalTime().toSecondOfDay()
        val elapsedHours = (secOfDay / 3600.0).coerceIn(0.0, 24.0)
        // 今日速率：elapsedHours 太小时用 0.5 小时下限，避免「刚过 0 点 1 条请求 → 每小时几百」爆炸
        val perHour = todayReq.toDouble() / elapsedHours.coerceAtLeast(0.5)

        // 近 7 天每日桶
        val days7 = ArrayList<Bucket>(CHART_DAYS)
        for (i in 0 until CHART_DAYS) {
            val d = from7.plusDays(i.toLong())
            val req = dayAgg[d]?.get(0) ?: 0L
            days7.add(Bucket(d.format(LABEL_FMT), req))
        }
        val sampleDays = days7.count { it.req > 0L }

        // 近 7 天日均：今天按已过时长折算成整天，再对 7 天平均
        val total7 = days7.sumOf { it.req }
        val elapsedFraction = (elapsedHours / 24.0).coerceIn(0.0, 1.0)
        val perDay7 = if (total7 <= 0L) {
            0.0
        } else {
            val sumPrev6 = total7 - todayReq
            // elapsedFraction 太小（刚过午夜）时不强行外推，直接按今日原始数计
            val todayProjected = if (elapsedFraction > 0.02) todayReq / elapsedFraction else todayReq.toDouble()
            (sumPrev6 + todayProjected) / CHART_DAYS.toDouble()
        }

        // 本月预计：优先「近 7 天日均 × 本月天数」；数据不足 2 天退回今日速率外推
        val daysInMonth = today.lengthOfMonth()
        val monthEnd = today.withDayOfMonth(daysInMonth).plusDays(1L).atStartOfDay(zone).toInstant()
        val hoursRemainingInMonth = (Duration.between(nowInstant, monthEnd).toMillis() / 3_600_000.0)
            .coerceAtLeast(0.0)
        val monthProjected = (if (sampleDays >= 2) {
            Math.round(perDay7 * daysInMonth)
        } else {
            Math.round(todayReq + perHour * hoursRemainingInMonth)
        }).coerceAtLeast(0L)
        val monthProjectedLow = Math.round(monthProjected * 0.75)
        val monthProjectedHigh = Math.round(monthProjected * 1.25)

        // 距每日上限
        val dailyLimit = Settings.get(ctx).state.value.dailyReqLimit
        val remainToday = if (dailyLimit > 0) maxOf(0L, dailyLimit.toLong() - todayReq) else -1L
        val hoursToLimit = if (dailyLimit > 0) {
            when {
                remainToday <= 0L -> 0.0
                perHour > 0.0 -> remainToday / perHour
                else -> -1.0
            }
        } else {
            -1.0
        }

        return Forecast(
            todayReq = todayReq,
            todayOk = todayOk,
            todayFail = todayFail,
            elapsedHours = elapsedHours,
            perHour = perHour,
            perDay7 = perDay7,
            monthProjected = monthProjected,
            monthProjectedLow = monthProjectedLow,
            monthProjectedHigh = monthProjectedHigh,
            dailyLimit = dailyLimit,
            remainToday = remainToday,
            hoursToLimit = hoursToLimit,
            days7 = days7,
            sampleDays = sampleDays,
        )
    }

    /** 扫一遍 usage.jsonl 的最近 31 天窗口，按天累加 [req, ok]；结果可被单槽缓存复用。 */
    private fun scanDayAgg(f: File, zone: ZoneId, from: LocalDate, today: LocalDate): HashMap<LocalDate, LongArray> {
        val dayAgg = HashMap<LocalDate, LongArray>(64)
        if (!f.exists()) return dayAgg
        try {
            f.bufferedReader().useLines { seq ->
                for (line in seq) {
                    if (line.isBlank()) continue
                    val row = try {
                        json.decodeFromString<Row>(line)
                    } catch (_: Exception) {
                        continue
                    }
                    val inst = parseInstant(row.t) ?: continue
                    val d = inst.atZone(zone).toLocalDate()
                    // 流式过滤：只统计最近 31 天窗口内的行，窗口外立即丢弃
                    if (d.isBefore(from) || d.isAfter(today)) continue
                    val arr = dayAgg.getOrPut(d) { LongArray(2) }
                    arr[0]++
                    if (row.status in 200..299) arr[1]++
                }
            }
        } catch (_: Exception) {
            // 读失败：用已聚合到的部分继续，不让整页崩
        }
        return dayAgg
    }

    /** RFC3339 / ISO8601 / 无时区写法都能吃；解析不出来返回 null（绝不抛）。 */
    private fun parseInstant(raw: String): Instant? {
        val v = raw.trim()
        if (v.isEmpty()) return null
        // 用 try/catch 而不是 runCatching：省掉每行最多 3 个 Result 对象的分配（逐行热路径）
        try { return OffsetDateTime.parse(v).toInstant() } catch (_: Exception) {}
        try { return Instant.parse(v) } catch (_: Exception) {}
        try { return LocalDateTime.parse(v, PLAIN_FMT).atZone(ZoneId.systemDefault()).toInstant() } catch (_: Exception) {}
        return null
    }
}
