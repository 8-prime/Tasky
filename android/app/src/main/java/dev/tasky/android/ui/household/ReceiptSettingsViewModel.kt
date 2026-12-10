package dev.tasky.android.ui.household

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.tasky.android.R
import dev.tasky.android.api.ApiException
import dev.tasky.android.api.ReceiptApi
import dev.tasky.api.ErrorCode
import dev.tasky.api.ReceiptModel
import dev.tasky.api.ReceiptProviderSettings
import dev.tasky.api.ReceiptProviderTestResult
import dev.tasky.api.UpdateReceiptProviderRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

data class ReceiptSettingsState(
    /** The server has receipt scanning turned off: nothing to show. */
    val off: Boolean = false,
    val loadError: Throwable? = null,
    val settings: ReceiptProviderSettings? = null,
    val editing: Boolean = false,
    val models: List<ReceiptModel>? = null,
    val modelsError: Throwable? = null,
    /** Typed in the form; kept in memory only and cleared once saved. */
    val apiKey: String = "",
    val model: String = "",
    /** "" for none. */
    val fallback: String = "",
    /** The fallback follows the model's suggestion until the user picks one. */
    val fallbackAuto: Boolean = true,
    val saving: Boolean = false,
    val formError: Throwable? = null,
    val testing: Boolean = false,
    val testResult: ReceiptProviderTestResult? = null,
    val testError: Throwable? = null,
) {
    val needsKey: Boolean get() = settings?.configured != true
    val canSave: Boolean get() = !saving && models != null && model.isNotEmpty() && (!needsKey || apiKey.isNotBlank())
}

/**
 * Receipt scanning in the household screen: the owner sets up an OpenRouter key and model
 * (docs/API.md, "Receipt scanning"); everyone else sees whether it's on. The same flow as the web
 * client's ReceiptScanning.svelte. [onChanged] refreshes the household (for `receipt_scanning`).
 */
class ReceiptSettingsViewModel(
    private val api: () -> ReceiptApi?,
    private val householdId: () -> String?,
    private val onChanged: suspend () -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(ReceiptSettingsState())
    val state: StateFlow<ReceiptSettingsState> = _state.asStateFlow()

    private val _saved = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    /** A confirmation to show (string resource) after saving. */
    val saved: SharedFlow<Int> = _saved.asSharedFlow()

    private suspend fun <T> call(block: suspend (ReceiptApi, String) -> T): T {
        val client = api() ?: throw IOException("Not signed in")
        val hid = householdId() ?: throw IOException("Not signed in")
        return block(client, hid)
    }

    /** (Re)loads the setup, e.g. when the household changed; an owner without one gets the form. */
    fun load(owner: Boolean) {
        viewModelScope.launch {
            try {
                val settings = call { a, h -> a.receiptProvider(h) }
                _state.update { it.copy(settings = settings, off = false, loadError = null) }
                if (!settings.configured && owner && !_state.value.editing) edit()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is ApiException && e.code == ErrorCode.NotFound) {
                    _state.update { it.copy(off = true) }
                } else {
                    _state.update { it.copy(loadError = e) }
                }
            }
        }
    }

    /** Opens the form with the current models (loading OpenRouter's list once). */
    fun edit() {
        val settings = _state.value.settings
        _state.update {
            it.copy(
                editing = true,
                formError = null,
                apiKey = "",
                model = settings?.model.orEmpty(),
                fallback = settings?.fallback_model.orEmpty(),
                fallbackAuto = settings?.configured != true,
                modelsError = null,
            )
        }
        if (_state.value.models != null) {
            pickDefault()
            return
        }
        viewModelScope.launch {
            try {
                val models = call { a, h -> a.receiptModels(h) }
                _state.update { it.copy(models = models) }
                pickDefault()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _state.update { it.copy(modelsError = e) }
            }
        }
    }

    private fun pickDefault() = _state.update { s ->
        val first = s.models?.firstOrNull()
        if (s.model.isEmpty() && first != null) s.copy(model = first.id, fallback = first.suggested_fallback.orEmpty()) else s
    }

    fun retryModels() {
        _state.update { it.copy(models = null) }
        edit()
    }

    fun cancelEdit() = _state.update { it.copy(editing = false, apiKey = "", formError = null) }

    fun setApiKey(key: String) = _state.update { it.copy(apiKey = key) }

    fun pickModel(id: String) = _state.update { s ->
        val fallback = if (s.fallbackAuto) s.models?.firstOrNull { it.id == id }?.suggested_fallback.orEmpty() else s.fallback
        s.copy(model = id, fallback = if (fallback == id) "" else fallback)
    }

    fun pickFallback(id: String) = _state.update { it.copy(fallback = id, fallbackAuto = false) }

    fun save() {
        val s = _state.value
        if (!s.canSave) return
        val wasOn = s.settings?.configured == true
        _state.update { it.copy(saving = true, formError = null) }
        viewModelScope.launch {
            try {
                val req = UpdateReceiptProviderRequest(
                    api_key = s.apiKey.trim().ifEmpty { null },
                    model = s.model,
                    fallback_model = s.fallback.takeIf { it.isNotEmpty() && it != s.model },
                )
                val settings = call { a, h -> a.setReceiptProvider(h, req) }
                _state.update {
                    it.copy(settings = settings, editing = false, apiKey = "", testResult = null, testError = null)
                }
                _saved.tryEmit(if (wasOn) R.string.receipts_saved_updated else R.string.receipts_saved_on)
                runCatching { onChanged() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _state.update { it.copy(formError = e) }
            } finally {
                _state.update { it.copy(saving = false) }
            }
        }
    }

    fun test() {
        if (_state.value.testing) return
        _state.update { it.copy(testing = true, testResult = null, testError = null) }
        viewModelScope.launch {
            try {
                val result = call { a, h -> a.testReceiptProvider(h) }
                _state.update { it.copy(testResult = result) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _state.update { it.copy(testError = e) }
            } finally {
                _state.update { it.copy(testing = false) }
            }
        }
    }

    fun remove() {
        viewModelScope.launch {
            try {
                call { a, h -> a.removeReceiptProvider(h) }
                _state.update {
                    it.copy(settings = ReceiptProviderSettings(configured = false), testResult = null, testError = null, formError = null)
                }
                runCatching { onChanged() }
                edit()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _state.update { it.copy(testError = e) }
            }
        }
    }
}
