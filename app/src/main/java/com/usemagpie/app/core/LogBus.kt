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

    fun emit(line: String) {
        val l = line.trimEnd('\n', '\r')
        if (l.isEmpty()) return
        _lines.tryEmit(l)
        synchronized(lock) {
            if (ring.size >= MAX_LINES) ring.removeFirst()
            ring.addLast(l)
        }
    }

    fun clear() {
        synchronized(lock) { ring.clear() }
    }

    /** 当前缓冲快照。调用方拿到的是一份独立副本，可以随便持有。 */
    fun snapshot(): List<String> = synchronized(lock) { ring.toList() }
}
