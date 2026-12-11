package com.usemagpie.app.ui.usage

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.usemagpie.app.core.GatewayManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 一条失败请求。字段与 usage.jsonl 对齐，只留页面要展示的 6 个。 */
data class FailRow(
    val t: String,
    val model: String,
    val provider: String,
    val status: Int,
    val ms: Long,
    val ep: String,
) {
    /** 列表里显示的时间（本地时区 MM-dd HH:mm），构造时算一次，不在重组里反复解析。 */
    val timeText: String = fmtTimeText(t)
}

/**
 * 失败明细：从 usage.jsonl 里挑出 status 不在 200..299 的行，按时间倒序，最多 [MAX_ROWS] 条。
 *
 * 读取走流式扫描（不把整文件解析成 List），只把「最近的失败行」留在有界双端队列里；
 * usage.jsonl 是追加写的，行序基本等于时间序，所以保留末尾 [SCAN_TAIL] 条再排序足够，
 * 同时能容忍少量乱序（时间戳精度到毫秒，偶尔会前后错位几条）。
 */
class FailuresViewModel(app: Application) : AndroidViewModel(app) {

    private val _rows = MutableStateFlow<List<FailRow>?>(null)
    val rows: StateFlow<List<FailRow>?> = _rows.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    init { load() }

    fun load() {
        if (_loading.value) return
        viewModelScope.launch {
            _loading.value = true
            val list = withContext(Dispatchers.IO) { readFailures() }
            _rows.value = list
            _loading.value = false
        }
    }

    /** 真正读文件（IO 线程调用）。读失败返回空列表，不抛给 UI。 */
    private fun readFailures(): List<FailRow> {
        val f = try {
            GatewayManager.get(getApplication()).usageFile()
        } catch (_: Exception) {
            return emptyList()
        }
        if (!f.exists()) return emptyList()

        val tail = ArrayDeque<FailRow>(SCAN_TAIL)
        try {
            f.bufferedReader().useLines { seq ->
                seq.forEach { line ->
                    if (line.isBlank()) return@forEach
                    val r = try {
                        json.decodeFromString<Row>(line)
                    } catch (_: Exception) {
                        return@forEach
                    }
                    if (r.status in 200..299) return@forEach // 成功行跳过
                    // status=0 是「没有状态码」的记录（连接失败等），也算失败，保留。
                    tail.addLast(
                        FailRow(
                            t = r.t,
                            model = r.model.ifBlank { if (r.kind.isNotBlank()) "(${r.kind})" else "?" },
                            provider = r.provider.ifBlank { "?" },
                            status = r.status,
                            ms = r.ms,
                            ep = r.ep,
                        )
                    )
                    while (tail.size > SCAN_TAIL) tail.removeFirst()
                }
            }
        } catch (_: Exception) {
            // 读中断（文件被轮转等）：用已读到的部分，页面照常展示
        }

        return tail
            .sortedByDescending { parseMillis(it.t) }
            .take(MAX_ROWS)
    }

    /** usage.jsonl 的单行结构：只声明用得到的字段，其余靠 ignoreUnknownKeys 丢掉。 */
    @Serializable
    private data class Row(
        val t: String = "",
        val provider: String = "",
        val model: String = "",
        val ms: Long = 0,
        val status: Int = 0,
        val ep: String = "",
        val kind: String = "",
        // usage.jsonl 里还有 in/out/cache_* 等字段，这里不声明，靠 ignoreUnknownKeys 跳过
    )

    companion object {
        /** 页面最多展示的条数。 */
        const val MAX_ROWS = 200

        /** 扫描时保留的失败行上限：比 MAX_ROWS 宽，用来吸收时间戳乱序。 */
        private const val SCAN_TAIL = 400

        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}

/** ISO 时间 → 本地 MM-dd HH:mm；解析不了就截前 16 个字符（不会让整行消失）。 */
private fun fmtTimeText(t: String): String = try {
    Instant.parse(t).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
} catch (_: Exception) {
    if (t.length >= 16) t.take(16) else t
}

/** 排序用的毫秒值；时间戳坏掉的排到最后。 */
private fun parseMillis(t: String): Long = try {
    Instant.parse(t).toEpochMilli()
} catch (_: Exception) {
    Long.MIN_VALUE
}
