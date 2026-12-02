package dev.tasky.android.ui

import androidx.compose.runtime.staticCompositionLocalOf

/** An activity that can hand the volume keys to a screen (cooking mode pages with them). */
interface VolumeKeyHost {
    /** Called on key down with `up = true` for volume up; null gives the keys back to the system. */
    var volumeKeys: ((up: Boolean) -> Unit)?
}

/** Overrides the activity as [VolumeKeyHost] (tests). */
val LocalVolumeKeyHost = staticCompositionLocalOf<VolumeKeyHost?> { null }
