package com.usemagpie.app.ui.home

import android.content.Context
import com.usemagpie.app.core.GatewayManager
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * 首页「今日请求」的增量统计。
 *
 * 只读 usage.jsonl 里**新增的字节**（记住上次读到的 offset），不重复解析历史行：
 * 文件长到几十万行时，全量解析（core/Usage.summarize）要几百毫秒，而首页每 2.5 秒
 * 刷新一次，绝不能挂在主线程做全量解析。
 *
 * 所有异常都在内部吞掉 —— 统计只是展示，失败时返回上一次的可用值（最多返回 0）。
 */
internal object TodayUsage {

    data class Today(val req: Int, val fail: Int)

    private val timeRe = Regex("\"t\"\\s*:\\s*\"([^\"]{4,48})\"")
    private val statusRe = Regex("\"status\"\\s*:\\s*(-?\\d+)")

    private var day: LocalDate? = null
    private var offset = 0L
    private var req = 0
    private var fail = 0

    @Synchronized
    fun read(ctx: Context): Today {
        val zone = runCatching { ZoneId.systemDefault() }.getOrNull() ?: return Today(req, fail)
        val today = runCatching { LocalDate.now(zone) }.getOrNull() ?: return Today(req, fail)

        // 跨天：清零重新统计（offset 也归零，因为「今天」的判定变了）
        if (day != today) {
            day = today
            offset = 0L
            req = 0
            fail = 0
        }

        val f = runCatching { GatewayManager.get(ctx).usageFile() }.getOrNull()
        if (f != null && f.isFile) runCatching { consume(f, today, zone) }
        return Today(req, fail)
    }

    private fun consume(f: File, today: LocalDate, zone: ZoneId) {
        val len = f.length()
        if (len < offset) offset = 0L          // 文件被截断/轮转
        if (len <= offset) return

        // 单次最多读 1 MiB：落后很多时分几次追上，避免一次性吃掉内存
        val want = (len - offset).coerceAtMost(1L shl 20).toInt()
        val bytes = f.inputStream().use { ins ->
            ins.channel.position(offset)
            val buf = ByteArray(want)
            var n = 0
            while (n < want) {
                val r = ins.read(buf, n, want - n)
                if (r <= 0) break
                n += r
            }
            buf.copyOf(n)
        }
        if (bytes.isEmpty()) return

        val text = String(bytes, Charsets.UTF_8)
        // 只消费以换行结尾的完整行；半行等下次补齐再读
        val cut = text.lastIndexOf('\n')
        if (cut < 0) return
        val complete = text.substring(0, cut + 1)
        offset += complete.toByteArray(Charsets.UTF_8).size

        complete.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val t = timeRe.find(line)?.groupValues?.get(1) ?: return@forEach
            val d = localDate(t, zone) ?: return@forEach
            if (d != today) return@forEach
            req++
            val status = statusRe.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 200
            if (status !in 200..299) fail++
        }
    }

    private fun localDate(raw: String, zone: ZoneId): LocalDate? = try {
        Instant.parse(raw).atZone(zone).toLocalDate()
    } catch (_: Exception) {
        try {
            OffsetDateTime.parse(raw).atZoneSameInstant(zone).toLocalDate()
        } catch (_: Exception) {
            null
        }
    }
}
