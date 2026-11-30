package dev.tasky.android.ui.components

import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider

/*
 * Keyboard (IME) handling for the windows Compose opens itself: dialogs and modal bottom sheets.
 *
 * The activity is edge-to-edge with `adjustResize` (see AndroidManifest.xml), so screens get the
 * keyboard as `WindowInsets.ime` and pad for it themselves. Dialogs and sheets are separate windows
 * with their own soft input mode:
 *
 * - Dialogs (decorFitsSystemWindows = true) come up with adjustPan (Compose passes "unspecified",
 *   which keeps the dialog theme's mode). The system shifts the dialog just far enough to show
 *   the cursor, so rows below the focused field (unit, note, buttons) stay under the keyboard.
 * - ModalBottomSheet sets SOFT_INPUT_ADJUST_NOTHING on API 30+. The sheet moves up through its own
 *   imePadding, but the window's visible display frame then still includes the keyboard area.
 *
 * ExposedDropdownMenu and Popup size and place menus with View.getWindowVisibleDisplayFrame(). That
 * frame only excludes the keyboard when the window's adjust mode isn't adjustNothing. So in the
 * dialog the unit menu hung off a half-hidden field, and in the sheet it opened downwards behind
 * the keyboard instead of flipping above its field.
 *
 * [AdjustResizeForIme] makes the hosting window use adjustResize. A floating dialog is then laid out
 * in the space above the keyboard, and dropdowns see the real space, so they flip up when needed.
 */

/**
 * Keeps the dialog or bottom-sheet window this is composed in on SOFT_INPUT_ADJUST_RESIZE.
 * Compose resets the soft input mode whenever the dialog recomposes, so the window's
 * attribute changes are intercepted, not just set once. No-op outside dialog windows.
 */
@Composable
fun AdjustResizeForIme() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.dialogWindow()
        if (window == null) {
            onDispose {}
        } else {
            val original = window.callback
            val guard = AdjustResizeCallback(original)
            window.callback = guard
            window.setSoftInputMode(withAdjustResize(window.attributes.softInputMode))
            onDispose { if (window.callback === guard) window.callback = original }
        }
    }
}

/** The window of the dialog (or bottom sheet) hosting [this], if any. */
internal fun View.dialogWindow(): Window? {
    var v: Any? = this
    while (v is View) {
        if (v is DialogWindowProvider) return v.window
        v = v.parent
    }
    return null
}

@Suppress("DEPRECATION") // SOFT_INPUT_ADJUST_RESIZE: still how a window says "resize for the IME"
internal fun withAdjustResize(softInputMode: Int): Int =
    (softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE

private class AdjustResizeCallback(private val delegate: Window.Callback) : Window.Callback by delegate {
    override fun onWindowAttributesChanged(attrs: WindowManager.LayoutParams) {
        // attrs is the window's own LayoutParams, so the change sticks.
        attrs.softInputMode = withAdjustResize(attrs.softInputMode)
        delegate.onWindowAttributesChanged(attrs)
    }

    // Java default methods aren't covered by `by delegate`.
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) =
        delegate.onProvideKeyboardShortcuts(data, menu, deviceId)

    override fun onPointerCaptureChanged(hasCapture: Boolean) = delegate.onPointerCaptureChanged(hasCapture)
}

/**
 * An [AlertDialog] for entering or editing something. It is laid out above the keyboard, its body
 * scrolls when the space left is too small (the focused field stays in view), and dropdowns in it
 * open where they can be seen.
 */
@Composable
fun EntryDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(8.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { androidx.compose.material3.Text(title) },
        text = {
            AdjustResizeForIme()
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = verticalArrangement, content = content)
        },
        confirmButton = confirmButton,
        dismissButton = dismissButton,
    )
}

/**
 * For a dropdown's box: scrolls it fully into view when its menu opens, so the menu is measured
 * against an anchor that isn't half under the keyboard or cut off by a scrolling dialog body.
 */
@Composable
fun rememberRevealOnExpand(expanded: Boolean): BringIntoViewRequester {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(expanded) { if (expanded) requester.bringIntoView() }
    return requester
}
