package com.usemagpie.app.ui.log

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.usemagpie.app.core.LogBus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class LogViewModel(app: Application) : AndroidViewModel(app) {
    private val _lines = MutableStateFlow<List<String>>(LogBus.snapshot())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    var paused = false
        private set

    init {
        viewModelScope.launch {
            LogBus.lines.collect { line ->
                if (!paused) {
                    val cur = _lines.value
                    _lines.value = if (cur.size > 3000) cur.subList(cur.size - 2900, cur.size) + line else cur + line
                }
            }
        }
    }

    fun setPaused(p: Boolean) { paused = p }
    fun clear() { LogBus.clear(); _lines.value = emptyList() }
    fun snapshotText(): String = _lines.value.joinToString("\n")
}
