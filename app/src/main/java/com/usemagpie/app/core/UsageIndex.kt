package com.usemagpie.app.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * usage.jsonl 的落盘增量索引，用来替代 [Usage.summarize] 每次全量扫文件。
 *
 * 记住已消费到的字节 offset，每轮只解析新增行；半行残留留到下一轮拼接。
 * 因为 days 是可变窗口，索引保存的是「按天明细」而不是一个总数：
 * 切 days 时从明细里重新挑 [from, today] 汇总即可，不用回头重扫文件。
 *
 * - 文件变短/换文件（轮转、清空、重写）→ offset 与全部明细作废，从头重建；
 * - 跨天不回滚历史：新的一天用新的 DayAgg，窗口 [from, today] 自然滑动；
 * - 首次调用从 offset=0 全量解析一次（要覆盖 days 历史），之后纯增量；
 * - IO 与解析都在 [Dispatchers.IO]，不阻塞主线程。
 */
object UsageIndex {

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

    /** 单日聚合：总量 + 按供应商(req,in,out,fail) + 按模型(req,in,out)。 */
    private class DayAgg {
        var req = 0L
        var ok = 0L
        var fail = 0L
        var inTok = 0L
        var outTok = 0L
        val prov = LinkedHashMap<String, LongArray>(16) // req,in,out,fail
        val model = LinkedHashMap<String, LongArray>(16) // req,in,out

        fun accept(r: Row) {
            val isOk = r.status in 200..299
            req++
            if (isOk) ok++ else fail++
            val tin = r.inTok.coerceAtLeast(0)
            val tout = r.outTok.coerceAtLeast(0)
            inTok += tin
            outTok += tout
            val pv = prov.getOrPut(r.provider.ifBlank { "?" }) { LongArray(4) }
            pv[0]++; pv[1] += tin; pv[2] += tout; if (!isOk) pv[3]++
            val mk = r.model.ifBlank { if (r.kind.isNotBlank()) "(${r.kind})" else "?" }
            val mv = model.getOrPut(mk) { LongArray(3) }
            mv[0]++; mv[1] += tin; mv[2] += tout
        }

        fun merge(o: DayAgg) {
            req += o.req; ok += o.ok; fail += o.fail
            inTok += o.inTok; outTok += o.outTok
            for ((k, v) in o.prov) {
                val t = prov.getOrPut(k) { LongArray(4) }
                for (i in 0..3) t[i] += v[i]
            }
            for ((k, v) in o.model) {
                val t = model.getOrPut(k) { LongArray(3) }
                for (i in 0..2) t[i] += v[i]
            }
        }
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val lock = Any()
    private val dayFmt = DateTimeFormatter.ofPattern("MM-dd")

    private var inited = false
    private var offset = 0L
    private var pending = ByteArray(0)
    private var indexedPath: String? = null
    /** key 用 LocalDate，避免跨年 MM-dd 撞车。 */
    private val daily = LinkedHashMap<LocalDate, DayAgg>(64)

    /** 挂起入口：真正干活的地方，跑在 Dispatchers.IO，不阻塞主线程。 */
    suspend fun summarizeAsync(context: Context, days: Int): Usage.Summary =
        withContext(Dispatchers.IO) { refreshAndBuild(context, days) }

    /**
     * 同步入口（对齐需求给的签名）。内部用 runBlocking 把 IO 挪到 IO 线程。
     * 主线程直接调会等结果；ViewModel 里建议用 [summarizeAsync]，或确保已在后台线程。
     */
    fun summarize(context: Context, days: Int): Usage.Summary =
        runBlocking(Dispatchers.IO) { refreshAndBuild(context, days) }

    /** 丢弃 offset 与全部聚合，下次调用从头重建。 */
    fun invalidate() {
        synchronized(lock) {
            inited = false
            offset = 0L
            pending = ByteArray(0)
            indexedPath = null
            daily.clear()
        }
    }

    private fun refreshAndBuild(context: Context, days: Int): Usage.Summary =
        synchronized(lock) {
            refresh(GatewayManager.get(context).usageFile())
            build(days)
        }

    /** 增量刷新：只读新增字节，先解到 delta，整体成功再合并进 daily 并推进 offset。 */
    private fun refresh(f: File) {
        val zone = ZoneId.systemDefault()
        if (!f.exists()) {
            inited = false; offset = 0L; pending = ByteArray(0); indexedPath = null
            daily.clear()
            return
        }
        val path = f.absolutePath
        val len = f.length()
        if (inited && (path != indexedPath || len < offset)) {
            // 轮转/截断/换文件：旧 offset 和聚合全作废
            offset = 0L; pending = ByteArray(0); daily.clear(); inited = false
        }
        indexedPath = path
        if (!inited) {
            offset = 0L                 // 首次全量：要覆盖 days 历史，不能像通知那样只 tail
            pending = ByteArray(0)
            inited = true
        }
        if (len <= offset) return

        val delta = LinkedHashMap<LocalDate, DayAgg>()
        var curPending = pending
        var pos = offset
        var readOk = false
        try {
            RandomAccessFile(f, "r").use { raf ->
                raf.seek(pos)
                val buf = ByteArray(MAX_CHUNK_BYTES)
                while (pos < len) {
                    val want = minOf(len - pos, MAX_CHUNK_BYTES.toLong()).toInt()
                    val n = raf.read(buf, 0, want)
                    if (n <= 0) break
                    curPending = feed(buf, n, zone, delta, curPending)
                    pos += n
                }
            }
            readOk = true
        } catch (_: Exception) {
            // 读失败：delta 与 pending 都不提交，下一轮从原 offset 重试
        }
        if (readOk) {
            for ((d, a) in delta) daily.getOrPut(d) { DayAgg() }.merge(a)
            pending = curPending
            offset = pos
        }
    }

    /** 切行喂给 target；不完整尾巴作为新 pending 返回，下一轮拼回。 */
    private fun feed(
        data: ByteArray, size: Int, zone: ZoneId,
        target: MutableMap<LocalDate, DayAgg>, pendingIn: ByteArray,
    ): ByteArray {
        val all = if (pendingIn.isEmpty()) data.copyOf(size) else pendingIn + data.copyOf(size)
        var start = 0
        var i = 0
        while (i < all.size) {
            if (all[i] == NEWLINE) {
                if (i > start) {
                    val line = String(all, start, i - start, Charsets.UTF_8).trimEnd('\r')
                    if (line.isNotBlank()) acceptLine(line, zone, target)
                }
                start = i + 1
            }
            i++
        }
        val rest = if (start < all.size) all.copyOfRange(start, all.size) else ByteArray(0)
        return if (rest.size > MAX_PENDING_BYTES) ByteArray(0) else rest // 坏数据兜底
    }

    private fun acceptLine(line: String, zone: ZoneId, target: MutableMap<LocalDate, DayAgg>) {
        val r = try {
            json.decodeFromString<Row>(line)
        } catch (_: Exception) {
            return
        }
        val d = try {
            Instant.parse(r.t).atZone(zone).toLocalDate()
        } catch (_: Exception) {
            return                       // 对齐 Usage：时间解析不出来就不计入
        }
        target.getOrPut(d) { DayAgg() }.accept(r)
    }

    /** 从 daily 挑 [from, today] 窗口汇总，字段与 [Usage.Summary] 一一对应。 */
    private fun build(days: Int): Usage.Summary {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val from = today.minusDays((days - 1).toLong())

        var inTok = 0L; var outTok = 0L; var ok = 0L; var fail = 0L
        val provMap = LinkedHashMap<String, LongArray>()
        val modelMap = LinkedHashMap<String, LongArray>()

        for ((d, agg) in daily) {
            if (d.isBefore(from) || d.isAfter(today)) continue
            ok += agg.ok; fail += agg.fail
            inTok += agg.inTok; outTok += agg.outTok
            for ((k, v) in agg.prov) {
                val t = provMap.getOrPut(k) { LongArray(4) }
                for (i in 0..3) t[i] += v[i]
            }
            for ((k, v) in agg.model) {
                val t = modelMap.getOrPut(k) { LongArray(3) }
                for (i in 0..2) t[i] += v[i]
            }
        }

        val byProvider = provMap.entries.sortedByDescending { it.value[0] }
            .map { Usage.ProviderAgg(it.key, it.value[0], it.value[1], it.value[2], it.value[3]) }
        val byModel = modelMap.entries.sortedByDescending { it.value[0] }
            .map { Usage.ModelAgg(it.key, it.value[0], it.value[1], it.value[2]) }

        val byDay = ArrayList<Pair<String, Long>>()
        val byDayDetail = ArrayList<Usage.DayAgg>()
        var d = from
        while (!d.isAfter(today)) {
            val key = d.format(dayFmt)
            val agg = daily[d]
            byDay.add(key to (agg?.req ?: 0L))
            byDayDetail.add(
                Usage.DayAgg(
                    day = key,
                    req = agg?.req ?: 0L,
                    ok = agg?.ok ?: 0L,
                    fail = agg?.fail ?: 0L,
                    inTok = agg?.inTok ?: 0L,
                    outTok = agg?.outTok ?: 0L,
                )
            )
            d = d.plusDays(1)
        }
        return Usage.Summary(
            from, today, ok + fail, ok, fail, inTok, outTok,
            byProvider, byModel, byDay, byDayDetail,
        )
    }

    private const val MAX_CHUNK_BYTES = 4 * 1024 * 1024
    private const val MAX_PENDING_BYTES = 8 * 1024 * 1024
    private val NEWLINE: Byte = 10
}
