package dev.tasky.android.ui

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import android.content.res.Resources
import dev.tasky.android.R
import dev.tasky.android.data.TaskyRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeoutOrNull

/** Text for the undo snackbar, resolved against resources when it's shown. */
sealed interface UndoMessage {
    fun resolve(resources: Resources): String

    data class Text(@StringRes val res: Int, val arg: String? = null) : UndoMessage {
        override fun resolve(resources: Resources): String =
            if (arg == null) resources.getString(res) else resources.getString(res, arg)
    }

    data class Count(@PluralsRes val res: Int, val count: Int) : UndoMessage {
        override fun resolve(resources: Resources): String = resources.getQuantityString(res, count, count)
    }

    companion object {
        /** "Deleted “Milk”". */
        fun deleted(name: String): UndoMessage = Text(R.string.undo_deleted, name)
    }
}

/**
 * Destructive edits happen at once (no confirmation dialog) and are offered here for undoing.
 * [MainScaffold] shows the latest one as a snackbar with an "Undo" action. A newer offer
 * replaces the snackbar; the earlier edit simply stays done, as it already is.
 *
 * Undo is sync-safe: the edit is committed right away, and undoing writes the old state back with
 * newer clocks (see [TaskyRepository.undo]), so nothing is lost if the app is killed meanwhile.
 */
class UndoController(private val repo: TaskyRepository) {
    class Offer(val message: UndoMessage, val undo: TaskyRepository.Undo, val onUndone: (() -> Unit)?)

    private val _offers = MutableSharedFlow<Offer>(extraBufferCapacity = 8)
    val offers: SharedFlow<Offer> = _offers.asSharedFlow()

    /** Offers [undo] (if the edit did anything). [onUndone] runs after the undo was applied. */
    fun offer(message: UndoMessage, undo: TaskyRepository.Undo?, onUndone: (() -> Unit)? = null) {
        if (undo != null) _offers.tryEmit(Offer(message, undo, onUndone))
    }

    suspend fun undo(offer: Offer) {
        repo.undo(offer.undo)
        offer.onUndone?.invoke()
    }
}

/** How long an undo snackbar stays up. */
const val UNDO_TIMEOUT_MS = 5_000L

/** True if the user tapped "Undo" within [UNDO_TIMEOUT_MS]. Cancelling (a newer offer) dismisses it. */
suspend fun SnackbarHostState.showUndo(message: String, actionLabel: String): Boolean {
    currentSnackbarData?.dismiss()
    val result = withTimeoutOrNull(UNDO_TIMEOUT_MS) {
        showSnackbar(message, actionLabel = actionLabel, withDismissAction = true, duration = SnackbarDuration.Indefinite)
    }
    return result == SnackbarResult.ActionPerformed
}

/**
 * The app-wide snackbar state, provided by [MainScaffold]. Each screen shows it in its own
 * Scaffold ([TaskySnackbarHost]) so snackbars sit above that screen's floating action button.
 */
val LocalSnackbarHostState = staticCompositionLocalOf { SnackbarHostState() }

@Composable
fun TaskySnackbarHost() = SnackbarHost(LocalSnackbarHostState.current)
