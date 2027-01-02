package com.usemagpie.app.core

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 解析 ~/.config/magpie/usage.jsonl 做用量统计。 */
object Usage {

    @Serializable
    private data class Row(
        val t: String = "",
        val agent: String = "",
        val provider: String = "",
        val host: String = "",
        val model: String = "",
        @SerialName("in") val inTok: Long = 0,
        @SerialName("out") val outTok: Long = 0,
        @SerialName("cache_read") val cacheRead: Long = 0,
        @SerialName("cache_write") val cacheWrite: Long = 0,
        val ms: Long = 0,
        val status: Int = 0,
        val ep: String = "",
        val kind: String = "",
        val source: String = "",
    )

    data class ProviderAgg(val provider: String, val req: Long, val inTok: Long, val outTok: Long, val fail: Long)
    data class ModelAgg(val model: String, val req: Long, val inTok: Long, val outTok: Long)

    /**
     * 单日明细：日期（MM-dd）+ 请求/成功/失败/入 token/出 token。
     * 只给「按天明细表」用；[Summary.byDay] 的柱状图数据保持不变。
     */
    data class DayAgg(
        val day: String,
        val req: Long,
        val ok: Long,
        val fail: Long,
        val inTok: Long,
        val outTok: Long,
    )

    data class Summary(
        val from: LocalDate,
        val to: LocalDate,
        val totalReq: Long,
        val okReq: Long,
        val failReq: Long,
        val inTok: Long,
        val outTok: Long,
        val byProvider: List<ProviderAgg>,
        val byModel: List<ModelAgg>,
        val byDay: List<Pair<String, Long>>,
        /** 与 [byDay] 同序同长度，逐日补齐窗口内的空白天（req = 0）。 */
        val byDayDetail: List<DayAgg> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun summarize(context: Context, days: Int): Summary {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val from = today.minusDays((days - 1).toLong())
        var total = 0L
        var inTok = 0L; var outTok = 0L; var ok = 0L; var fail = 0L
        val provMap = LinkedHashMap<String, LongArray>() // req,in,out,fail
        val modelMap = LinkedHashMap<String, LongArray>() // req,in,out
        val dayMap = LinkedHashMap<LocalDate, LongArray>() // req,ok,fail,in,out
        val dayFmt = DateTimeFormatter.ofPattern("MM-dd")

        // 单遍流式：原来 allRows() 先把整份文件 decode 成 List<Row> 再 filter（内存 O(全文件)），
        // 而且每行要 Instant.parse 两次（filter 一次、按天聚合再解析一次）。
        // 现在边读边判窗口，同一次解析出的 LocalDate 直接当按天聚合的 key → 内存 O(窗口天数)、解析减半。
        val f = GatewayManager.get(context).usageFile()
        if (f.exists()) {
            try {
                f.bufferedReader().useLines { seq ->
                    for (line in seq) {
                        if (line.isBlank()) continue
                        val r = try {
                            json.decodeFromString<Row>(line)
                        } catch (_: Exception) { continue }
                        val d = try {
                            Instant.parse(r.t).atZone(zone).toLocalDate()
                        } catch (_: Exception) { continue }
                        if (d.isBefore(from) || d.isAfter(today)) continue
                        total++
                        val isOk = r.status in 200..299
                        if (isOk) ok++ else fail++
                        inTok += r.inTok; outTok += r.outTok
                        val pv = provMap.getOrPut(r.provider.ifBlank { "?" }) { LongArray(4) }
                        pv[0]++; pv[1] += r.inTok; pv[2] += r.outTok; if (!isOk) pv[3]++
                        val mk = r.model.ifBlank { if (r.kind.isNotBlank()) "(${r.kind})" else "?" }
                        val mv = modelMap.getOrPut(mk) { LongArray(3) }
                        mv[0]++; mv[1] += r.inTok; mv[2] += r.outTok
                        val dv = dayMap.getOrPut(d) { LongArray(5) }
                        dv[0]++
                        if (isOk) dv[1]++ else dv[2]++
                        dv[3] += r.inTok; dv[4] += r.outTok
                    }
                }
            } catch (_: Exception) {
                // 读失败：用已聚合到的部分，不让统计整块失败
            }
        }

        val byProvider = provMap.entries.sortedByDescending { it.value[0] }
            .map { ProviderAgg(it.key, it.value[0], it.value[1], it.value[2], it.value[3]) }
        val byModel = modelMap.entries.sortedByDescending { it.value[0] }
            .map { ModelAgg(it.key, it.value[0], it.value[1], it.value[2]) }

        val byDay = ArrayList<Pair<String, Long>>()
        val byDayDetail = ArrayList<DayAgg>()
        var d = from
        while (!d.isAfter(today)) {
            val key = d.format(dayFmt)
            val dv = dayMap[d]
            val req = dv?.get(0) ?: 0L
            byDay.add(key to req)
            byDayDetail.add(
                DayAgg(
                    day = key,
                    req = req,
                    ok = dv?.get(1) ?: 0L,
                    fail = dv?.get(2) ?: 0L,
                    inTok = dv?.get(3) ?: 0L,
                    outTok = dv?.get(4) ?: 0L,
                )
            )
            d = d.plusDays(1)
        }

        return Summary(
            from, today, total, ok, fail, inTok, outTok,
            byProvider, byModel, byDay, byDayDetail,
        )
    }

    fun fmtTokens(v: Long): String = when {
        v >= 1_000_000 -> "%.2fM".format(v / 1_000_000.0)
        v >= 1_000 -> "%.1fK".format(v / 1_000.0)
        else -> v.toString()
    }

    /**
     * 把最近 [days] 天的请求明细导出成 CSV 文本（带 UTF-8 BOM，Excel 直接打开不乱码）。
     * 区间口径与 [summarize] 完全一致：本地时区、含今天往前推 days-1 天。
     *
     * 走流式读取：边读边判断日期，窗口外的行直接跳过，不构造中间 List。
     * （原实现先 allRows() 把整个文件解析成 List 再 filter，30 天导出时内存翻倍、还要全量解析。）
     */
    fun exportCsv(context: Context, days: Int): String {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val from = today.minusDays((days - 1).toLong())
        val sb = StringBuilder(4096)
        sb.append('\uFEFF') // UTF-8 BOM
        sb.append("时间,模型,供应商,Agent,状态,耗时(ms),输入token,输出token,cache_read,cache_write,接口\n")

        val f = GatewayManager.get(context).usageFile()
        if (!f.exists()) return sb.toString()
        try {
            f.bufferedReader().useLines { seq ->
                seq.forEach { line ->
                    if (line.isBlank()) return@forEach
                    val r = try {
                        json.decodeFromString<Row>(line)
                    } catch (_: Exception) {
                        return@forEach
                    }
                    val d = try {
                        Instant.parse(r.t).atZone(zone).toLocalDate()
                    } catch (_: Exception) {
                        return@forEach
                    }
                    if (d.isBefore(from) || d.isAfter(today)) return@forEach
                    sb.append(csvCell(r.t)).append(',')
                    sb.append(csvCell(r.model.ifBlank { r.kind })).append(',')
                    sb.append(csvCell(r.provider)).append(',')
                    sb.append(csvCell(r.agent)).append(',')
                    sb.append(r.status).append(',')
                    sb.append(r.ms).append(',')
                    sb.append(r.inTok).append(',')
                    sb.append(r.outTok).append(',')
                    sb.append(r.cacheRead).append(',')
                    sb.append(r.cacheWrite).append(',')
                    sb.append(csvCell(r.ep)).append('\n')
                }
            }
        } catch (_: Exception) {
            // 读失败就返回已拼好的部分，不让导出整块失败
        }
        return sb.toString()
    }

    /** CSV 单元格转义：含逗号/引号/换行时用双引号包裹，内部引号翻倍。 */
    private fun csvCell(raw: String): String {
        val s = raw.trim()
        return if (s.isEmpty() || s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + s.replace("\"", "\"\"") + "\""
        } else s
    }
}
