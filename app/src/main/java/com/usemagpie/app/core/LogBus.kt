package com.usemagpie.app.core

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * 进程输出总线：网关 stdout/stderr 逐行广播给日志屏；同时保留一份环形缓冲方便回看。
 *
 * 历史实现里除了 [lines] 还有一个 `MutableStateFlow<List<String>>` 形式的 buffer，
 * 每次 emit 都 `cur + line` 复制整个列表（满 2000 行时每行日志复制 2000 个引用），
 * 而实际没有任何订阅者——日志屏是从 [lines] 自己累积的。那段纯属白烧 CPU/GC，已删除。
 *
 * 现在环形缓冲用 [ArrayDeque] 原地增删，只有 [snapshot] 被调用时才物化成 List。
 */
object LogBus {
    private const val MAX_LINES = 2000

    private val _lines = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 512)
    val lines: SharedFlow<String> = _lines.asSharedFlow()

    private val ring = ArrayDeque<String>(MAX_LINES)
    private val lock = Any()

    // —— 落盘：写到外部私有目录，杀进程也不丢现场（便于排查「后台失效」到底发生了什么）——
    private var sink: java.io.File? = null
    private val fileLock = Any()

    /** 设定落盘文件（App.onCreate 里调用，指向 getExternalFilesDir 下的 magpie-app.log）。 */
    fun initFileSink(file: java.io.File) { sink = file }

    private fun appendFile(l: String) {
        val f = sink ?: return
        try {
            synchronized(fileLock) {
                if (f.length() > 2L * 1024 * 1024) {
                    runCatching { f.renameTo(java.io.File(f.path + ".1")) }
                }
                f.appendText(System.currentTimeMillis().toString() + " " + l + "\n")
            }
        } catch (_: Exception) { }
    }

    fun emit(line: String) {
        val l = line.trimEnd('\n', '\r')
        if (l.isEmpty()) return
        _lines.tryEmit(l)
        synchronized(lock) {
            if (ring.size >= MAX_LINES) ring.removeFirst()
            ring.addLast(l)
        }
        appendFile(l)
    }

    fun clear() {
        synchronized(lock) { ring.clear() }
    }

    /** 当前缓冲快照。调用方拿到的是一份独立副本，可以随便持有。 */
    fun snapshot(): List<String> = synchronized(lock) { ring.toList() }
}
