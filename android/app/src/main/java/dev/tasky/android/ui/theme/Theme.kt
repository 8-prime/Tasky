package dev.tasky.android.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarItemColors
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * The Tasky palette (see assets/brand/). Lime is an accent only: it never carries text on a
 * light background, teal text goes on lime instead.
 */
object TaskyPalette {
    val Teal = Color(0xFF26413C)
    val Sage = Color(0xFF8AB0AB)
    val Lime = Color(0xFFC8E087)
    val Raspberry = Color(0xFFB9314F)
    val Paper = Color(0xFFF6F4EE)
}

// Light: teal primary (top bars, buttons), lime primary container (FAB, nav indicator),
// lightened sage secondary container (chips, selected rows), raspberry tertiary.
internal val LightColors = lightColorScheme(
    primary = TaskyPalette.Teal,
    onPrimary = Color.White,
    primaryContainer = TaskyPalette.Lime,
    onPrimaryContainer = TaskyPalette.Teal,
    inversePrimary = TaskyPalette.Sage,
    secondary = Color(0xFF4D6662),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3E3E0),
    onSecondaryContainer = Color(0xFF1F3531),
    tertiary = TaskyPalette.Raspberry,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFD9DE),
    onTertiaryContainer = Color(0xFF5E1126),
    // An orange red, so errors don't read as the raspberry brand color.
    error = Color(0xFFAD4500),
    onError = Color.White,
    errorContainer = Color(0xFFFFDBC8),
    onErrorContainer = Color(0xFF4F1E00),
    background = Color(0xFFFAF9F5),
    onBackground = Color(0xFF1B1C1A),
    surface = Color(0xFFFAF9F5),
    onSurface = Color(0xFF1B1C1A),
    surfaceVariant = Color(0xFFDEE4E1),
    onSurfaceVariant = Color(0xFF434947),
    surfaceTint = TaskyPalette.Teal,
    inverseSurface = Color(0xFF2F3130),
    inverseOnSurface = Color(0xFFF1F1EC),
    outline = Color(0xFF737975),
    outlineVariant = Color(0xFFC2C8C5),
    scrim = Color.Black,
    surfaceBright = Color(0xFFFAF9F5),
    surfaceDim = Color(0xFFDBDAD5),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF4F3EF),
    surfaceContainer = Color(0xFFEFEEE9),
    surfaceContainerHigh = Color(0xFFE9E8E3),
    surfaceContainerHighest = Color(0xFFE3E3DE),
)

// Dark: sage primary, lime stays the accent, deep teal-tinted surfaces.
internal val DarkColors = darkColorScheme(
    primary = TaskyPalette.Sage,
    onPrimary = Color(0xFF0F2A26),
    primaryContainer = TaskyPalette.Lime,
    onPrimaryContainer = TaskyPalette.Teal,
    inversePrimary = TaskyPalette.Teal,
    secondary = Color(0xFFB2CCC7),
    onSecondary = Color(0xFF1D3531),
    secondaryContainer = Color(0xFF34504B),
    onSecondaryContainer = Color(0xFFD3E3E0),
    tertiary = Color(0xFFFFB2BD),
    onTertiary = Color(0xFF5E1126),
    tertiaryContainer = Color(0xFF8F1F3B),
    onTertiaryContainer = Color(0xFFFFD9DE),
    error = Color(0xFFFFB68C),
    onError = Color(0xFF4F1E00),
    errorContainer = Color(0xFF7A3300),
    onErrorContainer = Color(0xFFFFDBC8),
    background = Color(0xFF111514),
    onBackground = Color(0xFFE1E3E0),
    surface = Color(0xFF111514),
    onSurface = Color(0xFFE1E3E0),
    surfaceVariant = Color(0xFF3F4946),
    onSurfaceVariant = Color(0xFFC1C8C5),
    surfaceTint = TaskyPalette.Sage,
    inverseSurface = Color(0xFFE1E3E0),
    inverseOnSurface = Color(0xFF2E3230),
    outline = Color(0xFF8B9290),
    outlineVariant = Color(0xFF3F4946),
    scrim = Color.Black,
    surfaceBright = Color(0xFF373B39),
    surfaceDim = Color(0xFF111514),
    surfaceContainerLowest = Color(0xFF0C0F0E),
    surfaceContainerLow = Color(0xFF191D1C),
    surfaceContainer = Color(0xFF1D2220),
    surfaceContainerHigh = Color(0xFF272C2A),
    surfaceContainerHighest = Color(0xFF323735),
)

/** Screens with a teal top bar currently shown; while > 0 the status bar gets light icons. */
private val LocalBrandBars = staticCompositionLocalOf<MutableIntState?> { null }

@Composable
fun TaskyTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val brandBars = remember { mutableIntStateOf(0) }
    val view = LocalView.current
    if (!view.isInEditMode) {
        LaunchedEffect(view, dark) {
            val window = view.context.findActivity()?.window ?: return@LaunchedEffect
            snapshotFlow { !dark && brandBars.intValue == 0 }.collect { lightBackground ->
                WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = lightBackground
            }
        }
    }
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors) {
        CompositionLocalProvider(LocalBrandBars provides brandBars) {
            // A root Surface gives every screen the theme background and a matching content color.
            // Without it, text outside a Scaffold (e.g. onboarding) falls back to black, which is
            // unreadable on the dark window background.
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
        }
    }
}

/** Component colors that differ from the Material defaults. */
object TaskyColors {
    private val ColorScheme.isLight get() = background.luminance() > 0.5f

    /** Light: teal bar with white content. Dark: a raised surface, since a sage bar would glare. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun topAppBar(): TopAppBarColors {
        val c = MaterialTheme.colorScheme
        val (container, content) = if (c.isLight) c.primary to c.onPrimary else c.surfaceContainer to c.onSurface
        return TopAppBarDefaults.topAppBarColors(
            containerColor = container,
            scrolledContainerColor = container,
            titleContentColor = content,
            navigationIconContentColor = content,
            actionIconContentColor = content,
        )
    }

    /** Checked boxes in lime with a teal check; a teal border keeps the box visible on light backgrounds. */
    @Composable
    fun checkbox(): CheckboxColors {
        val c = MaterialTheme.colorScheme
        return CheckboxDefaults.colors(checkedColor = c.primaryContainer, checkmarkColor = c.onPrimaryContainer)
            .copy(checkedBorderColor = if (c.isLight) c.onPrimaryContainer else c.primaryContainer)
    }

    /** The active tab gets the lime indicator. */
    @Composable
    fun navigationBarItem(): NavigationBarItemColors {
        val c = MaterialTheme.colorScheme
        return NavigationBarItemDefaults.colors(
            indicatorColor = c.primaryContainer,
            selectedIconColor = c.onPrimaryContainer,
            selectedTextColor = c.onSurface,
        )
    }
}

/** Call while a top bar drawn with [TaskyColors.topAppBar] is shown, so the status bar icons stay readable on it. */
@Composable
internal fun BrandTopBarEffect() {
    val bars = LocalBrandBars.current ?: return
    DisposableEffect(bars) {
        bars.intValue++
        onDispose { bars.intValue-- }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
