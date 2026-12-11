package com.usemagpie.app.ui.usage

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.usemagpie.app.core.Usage
import com.usemagpie.app.core.UsageIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
            // 走落盘增量索引：首次全量、之后只读新增字节，30 天窗口切换不再重扫整个文件
            val s = UsageIndex.summarizeAsync(getApplication(), d)
            _summary.value = s
            _loading.value = false
        }
    }

    /** 生成当前区间的 CSV 文本（IO 线程），写文件由 UI 层走 SAF 完成。 */
    suspend fun exportCsv(): String = withContext(Dispatchers.IO) {
        Usage.exportCsv(getApplication(), _days.value)
    }

    /** SAF 建文件时的默认名：magpie-usage-7d-20261211-1359.csv */
    fun csvFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return "magpie-usage-${_days.value}d-$stamp.csv"
    }
}
