package com.usemagpie.app.ui.usage

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.usemagpie.app.core.Usage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class UsageViewModel(app: Application) : AndroidViewModel(app) {
    private val _days = MutableStateFlow(7)
    val days: StateFlow<Int> = _days.asStateFlow()

    private val _summary = MutableStateFlow<Usage.Summary?>(null)
    val summary: StateFlow<Usage.Summary?> = _summary.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    init { load(7) }

    fun setDays(d: Int) { _days.value = d; load(d) }

    fun load(d: Int = _days.value) {
        viewModelScope.launch {
            _loading.value = true
            val s = withContext(Dispatchers.IO) { Usage.summarize(getApplication(), d) }
            _summary.value = s
            _loading.value = false
        }
    }
}
