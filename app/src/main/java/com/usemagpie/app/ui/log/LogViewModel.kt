package com.usemagpie.app.ui.log

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.usemagpie.app.core.LogBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 日志屏的数据源。
 *
 * 性能要点（原来的实现有两个 O(n) 热点）：
 *  1. 每来一行都 `cur + line` 复制整个列表——3000 行时每行日志复制 3000 个引用；
 *  2. 每次复制后都写 StateFlow，等于每行日志触发一次 Compose 重组。
 *
 * 现在：环形缓冲用 [ArrayDeque] 原地增删，另起一个 120ms 的节流协程把缓冲物化成
 * 不可变 List 推给 UI。网关日志再密集，UI 也最多每 120ms 重组一次。
 */
class LogViewModel(app: Application) : AndroidViewModel(app) {

    private val ring = ArrayDeque<String>(MAX_LINES)

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    var paused = false
        private set

    /** 有新增但还没物化给 UI 的行。 */
    @Volatile
    private var dirty = false

    init {
        // 先用总线里已有的环形缓冲填一遍（从别的页面进来时能立刻看到历史）
        LogBus.snapshot().forEach { push(it) }
        flush()

        viewModelScope.launch {
            LogBus.lines.collect { line ->
                if (!paused) push(line)
            }
        }
        // 节流物化：把「每行一次」压成「最多每 120ms 一次」
        viewModelScope.launch {
            while (isActive) {
                delay(FLUSH_MS)
                if (dirty) flush()
            }
        }
    }

    private fun push(line: String) {
        if (ring.size >= MAX_LINES) ring.removeFirst()
        ring.addLast(line)
        dirty = true
    }

    private fun flush() {
        dirty = false
        _lines.value = ring.toList()
    }

    fun setPaused(p: Boolean) {
        paused = p
        // 暂停期间新行只进环形缓冲、不推给 UI；恢复时补一次，避免用户以为丢日志
        if (!p) flush()
    }

    fun clear() {
        ring.clear()
        LogBus.clear()
        _lines.value = emptyList()
    }

    fun snapshotText(): String = _lines.value.joinToString("\n")

    /** SAF 建文件时的默认名：magpie-log-20261211-1715.log */
    fun logFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return "magpie-log-$stamp.log"
    }

    /**
     * 把 [lines] 逐行写成 UTF-8 文本到 [uri]（SAF 给的一次性 Uri）。
     *
     * 全程在 IO 线程：拼字符串 + 写盘都不碰主线程。故意不先 joinToString 成一个大 String，
     * 3000 行时那样要额外复制一整份文本（约 1MB 字符数组），逐行写省掉这次拷贝。
     *
     * @return 写入的行数；空列表返回 0（会建出一个空文件）；失败返回 -1。
     */
    suspend fun exportTo(uri: Uri, lines: List<String>): Int = withContext(Dispatchers.IO) {
        try {
            val os = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                ?: return@withContext -1
            os.use { raw ->
                raw.bufferedWriter(Charsets.UTF_8).use { w ->
                    lines.forEachIndexed { i, line ->
                        if (i > 0) w.write("\n")
                        w.write(line)
                    }
                    w.flush()
                }
            }
            lines.size
        } catch (_: Exception) {
            -1
        }
    }

    private companion object {
        const val MAX_LINES = 3000
        const val FLUSH_MS = 120L
    }
}
