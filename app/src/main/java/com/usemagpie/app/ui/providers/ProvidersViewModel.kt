package com.usemagpie.app.ui.providers

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.Providers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ProvidersUi(
    val list: List<Providers.Provider> = emptyList(),
    val loading: Boolean = false,
    val message: String? = null,
)

class ProvidersViewModel(app: Application) : AndroidViewModel(app) {
    private val _ui = MutableStateFlow(ProvidersUi())
    val ui: StateFlow<ProvidersUi> = _ui.asStateFlow()

    init { reload() }

    fun reload() {
        viewModelScope.launch {
            _ui.value = _ui.value.copy(loading = true)
            val l = withContext(Dispatchers.IO) { Providers.list(getApplication()) }
            _ui.value = _ui.value.copy(list = l, loading = false)
        }
    }

    fun add(preset: String, key: String, onDone: () -> Unit) {
        viewModelScope.launch {
            _ui.value = _ui.value.copy(loading = true, message = null)
            val r = Providers.add(getApplication(), preset, key)
            _ui.value = _ui.value.copy(
                loading = false,
                message = r.fold({ AppStrings.g(R.string.usage_provider_added, preset) }, { AppStrings.g(R.string.usage_provider_action_failed, it.message?.take(200) ?: "") }),
            )
            reload()
            if (r.isSuccess) onDone()
        }
    }

    fun remove(id: String) {
        viewModelScope.launch {
            _ui.value = _ui.value.copy(loading = true)
            val r = Providers.remove(getApplication(), id)
            _ui.value = _ui.value.copy(loading = false, message = r.fold({ AppStrings.g(R.string.usage_provider_deleted, id) }, { AppStrings.g(R.string.usage_provider_action_failed, it.message?.take(200) ?: "") }))
            reload()
        }
    }

    fun clearMessage() { _ui.value = _ui.value.copy(message = null) }
}
