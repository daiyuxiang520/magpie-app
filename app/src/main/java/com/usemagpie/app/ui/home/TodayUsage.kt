package com.usemagpie.app.ui.home

import android.content.Context
import com.usemagpie.app.core.GatewayManager
import com.usemagpie.app.core.UsageTail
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
    private var req = 0
    private var fail = 0

    /** 增量读核心；首页和用量页共用同一套 offset/半行/轮转逻辑。 */
    private var tail: UsageTail? = null
    private var tailPath: String? = null

    @Synchronized
    fun read(ctx: Context): Today {
        val zone = runCatching { ZoneId.systemDefault() }.getOrNull() ?: return Today(req, fail)
        val today = runCatching { LocalDate.now(zone) }.getOrNull() ?: return Today(req, fail)

        // 跨天：清零重新统计，offset 也归零（「今天」的判定变了，今天的行可能在文件任意位置）
        if (day != today) {
            day = today
            req = 0
            fail = 0
            tail?.reset()
        }

        val f = runCatching { GatewayManager.get(ctx).usageFile() }.getOrNull()
        if (f != null && f.isFile) {
            val path = f.absolutePath
            val t = tail?.takeIf { tailPath == path }
                ?: UsageTail(f, 0L, MAX_CHUNK_BYTES).also { tail = it; tailPath = path }
            runCatching {
                t.poll { line ->
                    val ts = timeRe.find(line)?.groupValues?.get(1) ?: return@poll
                    val d = localDate(ts, zone) ?: return@poll
                    if (d != today) return@poll
                    req++
                    val status = statusRe.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 200
                    if (status !in 200..299) fail++
                }
            }
        }
        return Today(req, fail)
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

    /** 单次最多读 1 MiB：落后很多时分几次追上，避免一次性吃掉内存。 */
    private const val MAX_CHUNK_BYTES = 1L shl 20
}
