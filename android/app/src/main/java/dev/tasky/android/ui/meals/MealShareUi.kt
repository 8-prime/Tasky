package dev.tasky.android.ui.meals

import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.tasky.android.R
import dev.tasky.android.ui.errorMessage
import dev.tasky.api.MealShareResponse

/** Asking the server for a share code (docs/API.md, "Sharing meals"). */
sealed interface ShareCodeState {
    data object Loading : ShareCodeState
    data class Ready(val share: MealShareResponse) : ShareCodeState
    data class Failed(val error: Throwable) : ShareCodeState
}

/** Redeeming a share code from the Meals tab. */
data class RedeemState(val busy: Boolean = false, val error: Throwable? = null)

/** Shows the share code for a meal, with a button to send it through any app. */
@Composable
fun ShareMealDialog(mealName: String, state: ShareCodeState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val ready = state as? ShareCodeState.Ready
    val shareText = ready?.let { stringResource(R.string.meal_share_text, mealName, it.share.code) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.meal_share_title, mealName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                when (state) {
                    ShareCodeState.Loading -> Text(stringResource(R.string.meal_share_creating))
                    is ShareCodeState.Failed -> Text(
                        LocalResources.current.errorMessage(state.error),
                        color = MaterialTheme.colorScheme.error,
                    )
                    is ShareCodeState.Ready -> {
                        SelectionContainer {
                            Text(state.share.code, style = MaterialTheme.typography.headlineMedium)
                        }
                        val expires = DateUtils.formatDateTime(context, state.share.expires_at_ms, DateUtils.FORMAT_SHOW_DATE)
                        Text(stringResource(R.string.meal_share_help, expires), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_done)) } },
        dismissButton = {
            if (shareText != null) {
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText)
                    context.startActivity(Intent.createChooser(send, null))
                }) { Text(stringResource(R.string.meal_share_send)) }
            }
        },
    )
}

/** Asks for a share code; [onRedeem] makes the copy. */
@Composable
fun RedeemShareDialog(state: RedeemState, onRedeem: (String) -> Unit, onDismiss: () -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    val submit = { if (code.isNotBlank() && !state.busy) onRedeem(code) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.redeem_share_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.redeem_share_help), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.take(20) },
                    label = { Text(stringResource(R.string.redeem_share_label)) },
                    singleLine = true,
                    enabled = !state.busy,
                    isError = state.error != null,
                    supportingText = state.error?.let { { Text(LocalResources.current.errorMessage(it)) } },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = code.isNotBlank() && !state.busy) { Text(stringResource(R.string.action_add)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
