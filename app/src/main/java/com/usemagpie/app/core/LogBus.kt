package com.usemagpie.app.core

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** 进程输出总线：网关 stdout/stderr 逐行广播给日志屏；同时保留一份环形缓冲方便回看。 */
object LogBus {
    private const val MAX_LINES = 2000

    private val _lines = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 512)
    val lines: SharedFlow<String> = _lines.asSharedFlow()

    private val _buffer = MutableStateFlow<List<String>>(emptyList())
    val buffer: StateFlow<List<String>> = _buffer.asStateFlow()

    fun emit(line: String) {
        val l = line.trimEnd('\n', '\r')
        if (l.isEmpty()) return
        _lines.tryEmit(l)
        val cur = _buffer.value
        val next = if (cur.size >= MAX_LINES) cur.subList(cur.size - MAX_LINES + 1, cur.size) + l else cur + l
        _buffer.value = next
    }

    fun clear() { _buffer.value = emptyList() }

    fun snapshot(): List<String> = _buffer.value
}
