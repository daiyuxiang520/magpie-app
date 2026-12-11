package com.usemagpie.app.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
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
import java.util.Locale

/**
 * usage.jsonl 的「轻量增量」统计，专为通知栏这类需要反复读、又不能卡住进程的场景准备。
 *
 * 和 [Usage] 的区别：
 *  - [Usage] 每次 summarize 都全量扫文件，只用一次、允许慢；
 *  - 本类记住已读字节 offset，每轮只解析新增行，只维护「今日聚合 + 最近一次请求」。
 *
 * 增量策略：
 *  1) offset 指向已消费到的字节位置，下一轮 seek 过去只读新增部分；
 *  2) 首次读（offset==0）从文件尾部倒数 TAIL_BYTES 开始，不解析整个历史文件；
 *  3) 跨轮残留的半行放进 [pending]，下一轮拼回完整行（网关是追加写，可能读到半行）；
 *  4) 文件变短（轮转/清空/重写）→ 重置 offset 重新 tail；
 *  5) 单轮最多读 MAX_CHUNK_BYTES，超大增量分摊到后续轮次，避免一次分配几十 MB。
 *
 * 全部读取与解析都在 [Dispatchers.IO] 上执行，调用方（Service）只要 await 结果。
 */
class RequestStats(private val usageFile: File) {

    /** 生产用法：直接读网关落盘的 usage.jsonl。 */
    constructor(context: Context) : this(GatewayManager.get(context).usageFile())

    /** 单个模型的今日请求数。 */
    data class ModelUse(val model: String, val req: Long)

    /** 一次请求的简要信息（用于「最近一次请求」和「最近错误」）。 */
    data class ReqBrief(
        val model: String,
        val provider: String,
        val ms: Long,
        val status: Int,
        val ep: String,
        val atMs: Long,
    )

    /** 一次性快照，字段直接对应通知文案。 */
    data class Snapshot(
        val day: LocalDate,
        val req: Long = 0,
        val ok: Long = 0,
        val fail: Long = 0,
        val inTok: Long = 0,
        val outTok: Long = 0,
        val cacheRead: Long = 0,
        val cacheWrite: Long = 0,
        val topModels: List<ModelUse> = emptyList(),
        val last: ReqBrief? = null,
        val lastError: ReqBrief? = null,
        /** 首轮是否从文件尾部开始（true 表示今日计数可能是近似值）。 */
        val tailFirstRead: Boolean = false,
        /** 当前 usage.jsonl 大小，0 = 文件还不存在。 */
        val fileSize: Long = 0,
        /** 最近两轮累计解析过的行数，调试用。 */
        val linesScanned: Long = 0,
    )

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

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val lock = Any()

    private var inited = false
    private var offset = 0L
    private var pending = EMPTY
    private var day: LocalDate = LocalDate.now()

    private var req = 0L
    private var okCount = 0L
    private var failCount = 0L
    private var inTok = 0L
    private var outTok = 0L
    private var cacheRead = 0L
    private var cacheWrite = 0L
    private val modelReq = HashMap<String, Long>(32)
    private var last: ReqBrief? = null
    private var lastErr: ReqBrief? = null
    private var linesScanned = 0L
    private var tailFirst = false

    @Volatile
    private var lastSnapshot: Snapshot? = null

    /** 上一次成功读取的快照（没有则 null），给 UI/通知做同步读用。 */
    fun cached(): Snapshot? = lastSnapshot

    /** 增量读取一次，返回最新快照。挂在 IO 线程，不阻塞主线程。 */
    suspend fun read(): Snapshot = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val snap = try {
                readLocked()
            } catch (_: Exception) {
                // 极端情况下（文件被删/权限问题）退化到上一次快照，绝不抛给通知层
                lastSnapshot ?: emptySnapshot()
            }
            lastSnapshot = snap
            snap
        }
    }

    private fun readLocked(): Snapshot {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        if (today != day) resetDay(today) // 跨天：今日计数清零（服务常驻时也会走到）

        val f: File = usageFile
        if (!f.exists()) {
            offset = 0L
            pending = EMPTY
            inited = false
            return snapshot(0L)
        }

        val len = f.length()
        if (inited && len < offset) {
            // 文件被截断或轮转：旧 offset 和已累计的今日聚合都失效，一起重置
            offset = 0L
            pending = EMPTY
            inited = false
            resetDay(day)
            last = null
        }
        if (!inited) {
            offset = if (len > TAIL_BYTES) len - TAIL_BYTES else 0L
            tailFirst = true
            inited = true
        }
        if (len > offset) {
            var pos = offset
            try {
                RandomAccessFile(f, "r").use { raf ->
                    while (pos < len) {
                        val want = minOf(len - pos, MAX_CHUNK_BYTES).toInt()
                        if (want <= 0) break
                        val buf = ByteArray(want)
                        raf.seek(pos)
                        raf.readFully(buf)
                        pos += want
                        feed(buf, zone)
                    }
                }
                offset = pos
            } catch (_: Exception) {
                // 读失败：offset 不变，下一轮重试同一段
            }
        }
        return snapshot(len)
    }

    /** 把一批字节切成行喂给 [handleLine]，不完整的尾巴留到下一轮。 */
    private fun feed(data: ByteArray, zone: ZoneId) {
        val all = if (pending.isEmpty()) data else pending + data
        var start = 0
        var i = 0
        while (i < all.size) {
            if (all[i] == NEWLINE) {
                if (i > start) {
                    val line = String(all, start, i - start, Charsets.UTF_8).trimEnd('\r')
                    if (line.isNotBlank()) handleLine(line, zone)
                }
                start = i + 1
            }
            i++
        }
        pending = if (start < all.size) all.copyOfRange(start, all.size) else EMPTY
        // 单行异常超长（例如日志被截断破坏）：直接丢弃，避免 pending 无限增长
        if (pending.size > MAX_PENDING_BYTES) pending = EMPTY
    }

    private fun handleLine(line: String, zone: ZoneId) {
        val row = try {
            json.decodeFromString<Row>(line)
        } catch (_: Exception) {
            return
        }
        linesScanned++
        val tsMs = parseTsMs(row.t)
        val d = if (tsMs > 0) Instant.ofEpochMilli(tsMs).atZone(zone).toLocalDate() else null
        val brief = ReqBrief(
            model = displayModel(row),
            provider = row.provider,
            ms = row.ms,
            status = row.status,
            ep = row.ep,
            atMs = tsMs,
        )
        last = brief

        // 时间解析不出来：只用于「最近一次请求」，不进今日聚合
        if (d == null) return
        if (d.isBefore(day)) return // 首轮 tail 里昨天的行，不计入今日
        if (d.isAfter(day)) resetDay(d)
        req++
        if (row.status in 200..299) {
            okCount++
        } else {
            failCount++
            lastErr = brief
        }
        inTok += row.inTok.coerceAtLeast(0)
        outTok += row.outTok.coerceAtLeast(0)
        cacheRead += row.cacheRead.coerceAtLeast(0)
        cacheWrite += row.cacheWrite.coerceAtLeast(0)
        modelReq[brief.model] = (modelReq[brief.model] ?: 0L) + 1L
    }

    private fun displayModel(row: Row): String = when {
        row.model.isNotBlank() -> row.model
        row.kind.isNotBlank() -> "(${row.kind})"
        else -> "?"
    }

    private fun resetDay(d: LocalDate) {
        day = d
        req = 0
        okCount = 0
        failCount = 0
        inTok = 0
        outTok = 0
        cacheRead = 0
        cacheWrite = 0
        modelReq.clear()
        lastErr = null
    }

    private fun snapshot(fileSize: Long): Snapshot {
        val top = modelReq.entries
            .sortedByDescending { it.value }
            .take(3)
            .map { ModelUse(it.key, it.value) }
        return Snapshot(
            day = day,
            req = req,
            ok = okCount,
            fail = failCount,
            inTok = inTok,
            outTok = outTok,
            cacheRead = cacheRead,
            cacheWrite = cacheWrite,
            topModels = top,
            last = last,
            lastError = lastErr,
            tailFirstRead = tailFirst,
            fileSize = fileSize,
            linesScanned = linesScanned,
        )
    }

    private fun emptySnapshot(): Snapshot = Snapshot(day = day, tailFirstRead = tailFirst)

    private fun parseTsMs(raw: String): Long {
        val v = raw.trim()
        if (v.isEmpty()) return 0L
        // 1) 纯数字：epoch 秒 / 毫秒
        if (v.all { it.isDigit() }) {
            return when (v.length) {
                10 -> v.toLongOrNull()?.times(1000L) ?: 0L
                13 -> v.toLongOrNull() ?: 0L
                else -> v.toLongOrNull() ?: 0L
            }
        }
        // 2) ISO8601（magpie 写的就是这个）
        try {
            return Instant.parse(v).toEpochMilli()
        } catch (_: Exception) { }
        // 3) "2026-12-11 08:12:33" 这类无时区写法，按本机时区解释
        try {
            val ldt = java.time.LocalDateTime.parse(v, PLAIN_FMT)
            return ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        } catch (_: Exception) { }
        return 0L
    }

    companion object {
        /** 首轮最多回看 2MB（约 1 万行），足够覆盖当天，又不会卡首帧。 */
        private const val TAIL_BYTES = 2L * 1024 * 1024

        /** 单轮最多读 4MB 增量。 */
        private const val MAX_CHUNK_BYTES = 4L * 1024 * 1024

        /** 未闭合单行的上限，超过视为坏数据丢弃。 */
        private const val MAX_PENDING_BYTES = 8 * 1024 * 1024

        private val EMPTY = ByteArray(0)
        private const val NEWLINE = 10.toByte() // '\n'

        private val PLAIN_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

        /** token 数简写：1 234 567 → "1.2M"，340 000 → "340K"。 */
        fun fmtTok(v: Long): String = when {
            v >= 1_000_000_000L -> bigTrim(v / 1_000_000_000.0) + "B"
            v >= 1_000_000L -> bigTrim(v / 1_000_000.0) + "M"
            v >= 100_000L -> String.format(Locale.US, "%.0fK", v / 1_000.0)
            v >= 1_000L -> String.format(Locale.US, "%.1fK", v / 1_000.0)
            else -> v.toString()
        }

        private fun bigTrim(d: Double): String =
            if (d >= 100.0) String.format(Locale.US, "%.0f", d) else String.format(Locale.US, "%.1f", d)

        /**
         * 单次请求耗时：820ms / 41.0s / 1m22s / 1h02m。
         * 原先直接拼 `${ms}ms`，41 秒会显示成 41034ms，通知里挤爆一行。
         */
        fun fmtMs(ms: Long): String = when {
            ms <= 0L -> "0ms"
            ms < 1_000L -> "${ms}ms"
            ms < 59_950L -> String.format(Locale.US, "%.1fs", ms / 1000.0) // 59.95s 以下才带一位小数
            ms < 60_000L -> "1m00s"                                            // 避免四舍五入成 "60.0s"
            ms < 3_600_000L -> "${ms / 60_000L}m" + String.format(Locale.US, "%02ds", (ms % 60_000L) / 1000L)
            else -> "${ms / 3_600_000L}h" + String.format(Locale.US, "%02dm", (ms % 3_600_000L) / 60_000L)
        }

        /** 运行时长：3h12m / 12m / 45s / 2d3h。 */
        fun fmtDur(ms: Long): String {
            if (ms <= 0) return "0m"
            val s = ms / 1000
            val h = s / 3600
            val m = (s % 3600) / 60
            return when {
                h >= 24 -> "${h / 24}d${h % 24}h"
                h >= 1 -> "${h}h${m}m"
                m >= 1 -> "${m}m"
                else -> "${s}s"
            }
        }
    }
}
