package com.usemagpie.app.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil

/**
 * 模型 × 上游（provider）交叉聚合 —— 「模型/上游对比」页的数据层。
 *
 * 数据源：`usage.jsonl`（[GatewayManager.usageFile]），每行一条请求，字段与 [Usage] 一致。
 * 与 [Usage.summarize] 的区别：那份只有 byModel / byProvider 两个独立维度，
 * 这里要的是「同一个 model 经不同 provider」的交叉切片，用于判断同一模型走哪条上游更快/更稳。
 *
 * 口径：
 *  - 成功 = `status in 200..299`，其余算失败；
 *  - 请求数 = 窗口内所有行（含延迟无效的）；
 *  - 延迟只统计 `ms > 0` 的行，`ms <= 0` 计入请求数但不进平均 / P95；
 *  - P95 = 该组所有 `ms > 0` 升序排序后，`ceil(0.95 * n) - 1` 位置的值。
 *
 * 内存：整份文件流式逐行解析（bufferedReader().useLines），不构造全量 List；
 *       每个 model×provider 分组只保留一份「原始 ms 样本」用于算 P95，
 *       样本数超过 [MS_SAMPLE_CAP] 后不再增长（P95 退化为前 N 条的近似，页面注明）。
 */
object CompareStats {

    /** 单条交叉聚合结果：某个 model 走某个 provider 的窗口内统计。 */
    data class Row(
        val model: String,
        val provider: String,
        val req: Long,
        val ok: Long,
        val fail: Long,
        val avgMs: Long,
        val p95Ms: Long,
        val okRate: Double,
    )

    /** 同一 model 下按 provider 拆分的一组结果；[rows] 已按 avgMs 升序（延迟越低越靠前）。 */
    data class ModelGroup(val model: String, val rows: List<Row>)

    /** 与 usage.jsonl 对齐的最小字段集；其余字段 ignoreUnknownKeys 忽略。 */
    @Serializable
    private data class Raw(
        val t: String = "",
        val provider: String = "",
        val model: String = "",
        val ms: Long = 0,
        val status: Int = 0,
        val kind: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * 每个 model×provider 组最多保留的延迟样本数。
     * 31 天窗口一般几十万行以内，单组通常远小于此；极端大组超出后只保留前 N 条（P95 近似）。
     */
    const val MS_SAMPLE_CAP = 20_000

    // 小缓存（有界，最多 4 条）：同一天内来回切「近 7 天 / 近 30 天」不必每次重扫整份 usage.jsonl。
    // key 内含 路径+长度+mtime+days+today，文件或日期一变自然失效。
    private val cacheLock = Any()
    private val computeCache = LinkedHashMap<String, List<ModelGroup>>()

    /** 单个 model×provider 的聚合累加器：计数 + 延迟样本。 */
    private class GroupAgg {
        var req = 0L
        var ok = 0L
        var fail = 0L
        private var msSum = 0L
        private var msCount = 0L

        /** 原始 ms 样本，按需扩容到 [MS_SAMPLE_CAP]；用原生 LongArray 避免装箱膨胀。 */
        private var samples = LongArray(64)
        private var n = 0

        fun accept(isOk: Boolean, ms: Long) {
            req++
            if (isOk) ok++ else fail++
            if (ms <= 0) return          // 延迟无效：只计请求数，不进平均 / P95
            msSum += ms
            msCount++
            if (n < samples.size) {
                samples[n++] = ms
            } else if (n < MS_SAMPLE_CAP) {
                samples = samples.copyOf(minOf(samples.size * 2, MS_SAMPLE_CAP))
                samples[n++] = ms
            }
            // n 已达 cap：后续样本丢弃，P95 保持「前 N 条」近似
        }

        fun avgMs(): Long = if (msCount == 0L) 0L else msSum / msCount

        fun p95Ms(): Long {
            if (n == 0) return 0L
            val sorted = samples.copyOf(n)
            sorted.sort()
            val idx = (ceil(0.95 * n).toInt() - 1).coerceIn(0, n - 1)
            return sorted[idx]
        }

        fun toRow(model: String, provider: String): Row {
            val r = req
            return Row(
                model = model,
                provider = provider,
                req = r,
                ok = ok,
                fail = fail,
                avgMs = avgMs(),
                p95Ms = p95Ms(),
                okRate = if (r == 0L) 0.0 else ok.toDouble() / r,
            )
        }
    }

    /**
     * 聚合最近 [days] 天（含今天，按本地时区）的 model×provider 交叉统计。
     *
     * 返回分组排序：有 >=2 个 provider 的 model 排前面（可对比），单 provider 的排后面；
     * 同层内按窗口内总请求数降序。没有任何数据时返回空列表（页面据此显示空态）。
     *
     * 同步阻塞（文件 IO），UI 层请用 [computeAsync] 或自行切到 IO 线程。
     */
    fun compute(ctx: Context, days: Int = 30): List<ModelGroup> {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val from = today.minusDays((days - 1).coerceAtLeast(0).toLong())

        val file = GatewayManager.get(ctx).usageFile()
        if (!file.exists()) return emptyList()

        val sig = "${file.absolutePath}|${file.length()}|${file.lastModified()}|$days|$today"
        synchronized(cacheLock) { computeCache[sig]?.let { return it } }

        // model -> (provider -> 聚合)
        val byModel = LinkedHashMap<String, LinkedHashMap<String, GroupAgg>>(64)

        try {
            file.bufferedReader().useLines { seq ->
                seq.forEach { line ->
                    if (line.isBlank()) return@forEach
                    val raw = try {
                        json.decodeFromString<Raw>(line)
                    } catch (_: Exception) {
                        return@forEach
                    }
                    val day = try {
                        Instant.parse(raw.t).atZone(zone).toLocalDate()
                    } catch (_: Exception) {
                        return@forEach        // 时间解析不出来就不计入（对齐 Usage）
                    }
                    if (day.isBefore(from) || day.isAfter(today)) return@forEach

                    // 与 Usage 一致的兜底命名：空 model 用 (kind) 或 "?"
                    val model = raw.model.ifBlank { if (raw.kind.isNotBlank()) "(${raw.kind})" else "?" }
                    val provider = raw.provider.ifBlank { "?" }
                    val agg = byModel.getOrPut(model) { LinkedHashMap(8) }
                        .getOrPut(provider) { GroupAgg() }
                    agg.accept(raw.status in 200..299, raw.ms)
                }
            }
        } catch (_: Exception) {
            // 读失败：返回已聚合的部分，不让整页崩
        }

        val groups = ArrayList<ModelGroup>(byModel.size)
        for ((model, provMap) in byModel) {
            val rows = provMap.map { (provider, agg) -> agg.toRow(model, provider) }
                // avgMs<=0 表示该 provider 在窗口内没有任何有效延迟（ms 全 <=0）：
                // 不能当成「最快」排最前，视作 Long.MAX_VALUE 排到最后。
                .sortedBy { if (it.avgMs <= 0L) Long.MAX_VALUE else it.avgMs }
            if (rows.isNotEmpty()) groups.add(ModelGroup(model, rows))
        }

        val result = groups.sortedWith(
            compareBy<ModelGroup> { if (it.rows.size >= 2) 0 else 1 }
                .thenByDescending { g -> g.rows.sumOf { it.req } }
                .thenBy { it.model }
        )
        synchronized(cacheLock) {
            if (computeCache.size >= 4) computeCache.clear()
            computeCache[sig] = result
        }
        return result
    }

    /** [compute] 的挂起版本：切到 IO 线程，避免主线程读文件。 */
    suspend fun computeAsync(ctx: Context, days: Int = 30): List<ModelGroup> =
        withContext(Dispatchers.IO) { compute(ctx, days) }
}
