package dev.tasky.android.ui.household

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.tasky.android.R
import dev.tasky.android.domain.Receipts
import dev.tasky.android.ui.ReceiptContext
import dev.tasky.android.ui.LocalSnackbarHostState
import dev.tasky.android.ui.components.ConfirmDialog
import dev.tasky.android.ui.receiptErrorMessage
import dev.tasky.api.ReceiptModel
import dev.tasky.api.ReceiptProviderTestResult

/** `≈ $0.0043 per receipt`, `price unknown` or `free`. */
@Composable
internal fun costText(usd: Double?): String = when {
    usd == null -> stringResource(R.string.receipts_cost_unknown)
    usd == 0.0 -> stringResource(R.string.receipts_cost_free)
    else -> stringResource(R.string.receipts_cost, Receipts.costAmount(usd))
}

@Composable
private fun testResultText(r: ReceiptProviderTestResult): String {
    val seconds = String.format(LocalConfiguration.current.locales[0], "%.1f", r.seconds)
    return stringResource(if (r.ok) R.string.receipts_test_ok else R.string.receipts_test_mistakes, r.lines_matched, r.lines_expected, seconds)
}

/**
 * The "Receipt scanning" section of the household screen. [owner]: the signed-in user owns the
 * household and may set it up; [scanning] is the household's `receipt_scanning`, so the section
 * reloads when the owner changes it on another device.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReceiptSettingsSection(vm: ReceiptSettingsViewModel, owner: Boolean, ownerName: String?, scanning: Boolean) {
    val s by vm.state.collectAsState()
    val res = LocalResources.current
    val context = LocalContext.current
    var confirmRemove by remember { mutableStateOf(false) }
    LaunchedEffect(owner, scanning) { vm.load(owner) }
    val snackbar = LocalSnackbarHostState.current
    LaunchedEffect(vm) { vm.saved.collect { snackbar.showSnackbar(res.getString(it)) } }
    if (s.off) return
    fun message(e: Throwable) = res.receiptErrorMessage(e, ReceiptContext.Setup, owner = true)

    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.receipts_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        val settings = s.settings
        val muted = LocalContentColor.current.copy(alpha = 0.72f)
        when {
            s.loadError != null -> Text(stringResource(R.string.receipts_load_error, message(s.loadError!!)), color = MaterialTheme.colorScheme.error)
            settings == null -> Unit
            else -> {
                val model = settings.model
                if (settings.configured && model != null) {
                    val fallback = settings.fallback_model
                    Text(
                        if (fallback != null) {
                            stringResource(R.string.receipts_on_fallback, Receipts.modelLabel(model), Receipts.modelLabel(fallback))
                        } else {
                            stringResource(R.string.receipts_on, Receipts.modelLabel(model))
                        },
                    )
                    Text(stringResource(R.string.receipts_on_help), style = MaterialTheme.typography.bodySmall, color = muted)
                } else {
                    Text(stringResource(R.string.receipts_off))
                    if (!owner) {
                        Text(
                            stringResource(R.string.receipts_off_member, ownerName ?: stringResource(R.string.receipts_owner_fallback_name)),
                            style = MaterialTheme.typography.bodySmall,
                            color = muted,
                        )
                    }
                }
                if (owner && settings.configured && !s.editing) {
                    settings.key_hint?.let {
                        Text(stringResource(R.string.receipts_key_hint, it), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = vm::test, enabled = !s.testing) {
                            Icon(Icons.Filled.Check, null, Modifier.padding(end = 6.dp).size(18.dp))
                            Text(stringResource(R.string.receipts_test))
                        }
                        TextButton(onClick = vm::edit) {
                            Icon(Icons.Filled.Edit, null, Modifier.padding(end = 6.dp).size(18.dp))
                            Text(stringResource(R.string.receipts_change))
                        }
                        TextButton(onClick = { confirmRemove = true }) {
                            Icon(Icons.Filled.Delete, null, Modifier.padding(end = 6.dp).size(18.dp), tint = MaterialTheme.colorScheme.error)
                            Text(stringResource(R.string.receipts_remove), color = MaterialTheme.colorScheme.error)
                        }
                    }
                    when {
                        s.testing -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(stringResource(R.string.receipts_testing), style = MaterialTheme.typography.bodySmall)
                        }
                        s.testResult != null -> Text(
                            testResultText(s.testResult!!),
                            color = if (s.testResult!!.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                        s.testError != null -> Text(message(s.testError!!), color = MaterialTheme.colorScheme.error)
                    }
                } else if (owner && s.editing) {
                    SetupForm(s, vm, ::message, onOpenKeys = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, "https://openrouter.ai/settings/keys".toUri()))
                        }
                    })
                }
            }
        }
    }
    if (confirmRemove) {
        ConfirmDialog(
            title = stringResource(R.string.receipts_remove_title),
            text = stringResource(R.string.receipts_remove_text),
            confirm = R.string.receipts_turn_off,
            onDismiss = { confirmRemove = false },
        ) {
            confirmRemove = false
            vm.remove()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupForm(s: ReceiptSettingsState, vm: ReceiptSettingsViewModel, message: (Throwable) -> String, onOpenKeys: () -> Unit) {
    val settings = s.settings ?: return
    val muted = LocalContentColor.current.copy(alpha = 0.72f)
    Text(stringResource(R.string.receipts_setup_help), style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = onOpenKeys, contentPadding = PaddingValues(0.dp)) {
        Text(stringResource(R.string.receipts_open_keys))
    }
    OutlinedTextField(
        value = s.apiKey,
        onValueChange = vm::setApiKey,
        label = { Text(stringResource(R.string.receipts_api_key)) },
        placeholder = { Text(settings.key_hint?.let { stringResource(R.string.receipts_api_key_keep, it) } ?: "sk-or-v1-…") },
        supportingText = {
            Text(stringResource(if (settings.key_hint != null) R.string.receipts_api_key_keep_help else R.string.receipts_api_key_help))
        },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
    val models = s.models
    when {
        s.modelsError != null -> {
            Text(stringResource(R.string.receipts_models_error, message(s.modelsError)), color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = vm::retryModels) { Text(stringResource(R.string.receipts_try_again)) }
        }
        models == null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.receipts_models_loading), color = muted)
        }
        else -> {
            ModelPicker(models, s.model, R.string.receipts_model, none = null, onPick = vm::pickModel)
            ModelPicker(models.filter { it.id != s.model }, s.fallback, R.string.receipts_fallback, none = stringResource(R.string.receipts_fallback_none), onPick = vm::pickFallback)
            Text(stringResource(R.string.receipts_fallback_help), style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
    s.formError?.let { Text(message(it), color = MaterialTheme.colorScheme.error) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
        Button(onClick = vm::save, enabled = s.canSave) {
            if (s.saving) {
                CircularProgressIndicator(Modifier.padding(end = 8.dp).size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                Text(stringResource(R.string.receipts_checking_key))
            } else {
                Text(stringResource(if (settings.configured) R.string.action_save else R.string.receipts_turn_on))
            }
        }
        if (settings.configured) {
            TextButton(onClick = vm::cancelEdit, enabled = !s.saving) { Text(stringResource(R.string.action_cancel)) }
        }
    }
}

/**
 * Picks an OpenRouter model for reading receipts: the recommended ones (with their cost per receipt),
 * or "Other model…" for a searchable list of the rest, which weren't tested. [none]: offer "no model".
 */
@Composable
private fun ModelPicker(models: List<ReceiptModel>, value: String, label: Int, none: String?, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = models.firstOrNull { it.id == value }
    val untested = Receipts.isUntested(value, models)
    val text = when {
        value.isEmpty() -> none.orEmpty()
        current != null -> "${current.name} · ${costText(current.cost_per_receipt_usd)}"
        else -> stringResource(R.string.receipts_model_gone, value)
    }
    Column {
        Box(Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = text,
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(label)) },
                modifier = Modifier.fillMaxWidth(),
            )
            // A read-only text field swallows taps: an invisible layer on top opens the list.
            Box(Modifier.matchParentSize().clickable(onClickLabel = stringResource(label)) { open = true })
        }
        if (untested) {
            Text(stringResource(R.string.receipts_custom_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
    if (open) {
        ModelDialog(models, value, stringResource(label), none, onDismiss = { open = false }) {
            onPick(it)
            open = false
        }
    }
}

@Composable
private fun ModelDialog(models: List<ReceiptModel>, value: String, title: String, none: String?, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val recommended = models.filter { it.recommended }
    val others = models.count { !it.recommended }
    val current = models.firstOrNull { it.id == value }
    val muted = LocalContentColor.current.copy(alpha = 0.72f)

    @Composable
    fun option(id: String, name: String, detail: String?) = ListItem(
        modifier = Modifier.clickable { onPick(id) },
        headlineContent = { Text(name) },
        supportingContent = detail?.let { { Text(it, style = MaterialTheme.typography.bodySmall) } },
        trailingContent = if (id == value) ({ Icon(Icons.Filled.Check, null) }) else null,
    )

    @Composable
    fun header(text: String) = Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (searching) {
                val matches = remember(query, models) { Receipts.searchModels(models, query) }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(stringResource(R.string.receipts_search_models, others)) },
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(stringResource(R.string.receipts_search_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    if (matches.isEmpty()) Text(stringResource(R.string.receipts_no_matches), color = muted)
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(matches, key = { it.id }) { m -> option(m.id, m.name, "${m.id} · ${costText(m.cost_per_receipt_usd)}") }
                    }
                }
            } else {
                LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    if (none != null) item(key = "none") { option("", none, null) }
                    item(key = "h-recommended") { header(stringResource(R.string.receipts_recommended)) }
                    items(recommended, key = { it.id }) { m -> option(m.id, m.name, costText(m.cost_per_receipt_usd)) }
                    if (Receipts.isUntested(value, models)) {
                        item(key = "h-custom") { header(stringResource(R.string.receipts_not_tested)) }
                        item(key = "custom") {
                            option(
                                value,
                                current?.name ?: stringResource(R.string.receipts_model_gone, value),
                                current?.let { "${it.id} · ${costText(it.cost_per_receipt_usd)}" },
                            )
                        }
                    }
                    if (others > 0) {
                        item(key = "other") {
                            ListItem(
                                modifier = Modifier.clickable { searching = true },
                                headlineContent = { Text(stringResource(R.string.receipts_other_model)) },
                                leadingContent = { Icon(Icons.Filled.Search, null) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { if (searching) searching = false else onDismiss() }) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
