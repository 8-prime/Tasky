package dev.tasky.android.ui.meals

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import coil3.compose.AsyncImage
import dev.tasky.android.R
import dev.tasky.android.domain.fold
import dev.tasky.api.Diet
import dev.tasky.api.RecipeDifficulty

/** Container/content color pairs of the theme that a placeholder tile picks from. */
private fun ColorScheme.tilePairs(): List<Pair<Color, Color>> = listOf(
    primaryContainer to onPrimaryContainer,
    secondaryContainer to onSecondaryContainer,
    tertiaryContainer to onTertiaryContainer,
    primary to onPrimary,
    secondary to onSecondary,
    tertiary to onTertiary,
)

/** Same name, same color, on every device (String.hashCode is specified). */
internal fun tileIndex(name: String, colors: Int): Int = Math.floorMod(fold(name).hashCode(), colors)

/**
 * The meal's photo, or its initial on a colored tile when there is no photo or it can't be
 * loaded (offline without a cached copy, broken link).
 */
@Composable
fun MealImage(imageUrl: String?, name: String, modifier: Modifier = Modifier, small: Boolean = false) {
    var failed by remember(imageUrl) { mutableStateOf(false) }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (imageUrl.isNullOrBlank() || failed) {
            MealPlaceholder(name, Modifier.fillMaxSize(), small)
        } else {
            AsyncImage(
                model = imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
            )
        }
    }
}

@Composable
private fun MealPlaceholder(name: String, modifier: Modifier, small: Boolean) {
    val pairs = MaterialTheme.colorScheme.tilePairs()
    val (bg, fg) = pairs[tileIndex(name, pairs.size)]
    val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    Box(modifier.background(bg), contentAlignment = Alignment.Center) {
        Text(
            initial,
            color = fg,
            fontWeight = FontWeight.SemiBold,
            style = if (small) MaterialTheme.typography.titleMedium else MaterialTheme.typography.displayMedium,
        )
    }
}

@Composable
fun difficultyLabel(d: RecipeDifficulty): String = stringResource(
    when (d) {
        RecipeDifficulty.Easy -> R.string.difficulty_easy
        RecipeDifficulty.Medium -> R.string.difficulty_medium
        RecipeDifficulty.Hard -> R.string.difficulty_hard
    },
)

@Composable
fun dietLabel(d: Diet): String = stringResource(
    when (d) {
        Diet.Vegetarian -> R.string.diet_vegetarian
        Diet.Vegan -> R.string.diet_vegan
        Diet.Pescatarian -> R.string.diet_pescatarian
        Diet.GlutenFree -> R.string.diet_gluten_free
        Diet.DairyFree -> R.string.diet_dairy_free
    },
)

/** `25 min`, `1 h 30 min`. */
@Composable
fun minutesLabel(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0 -> stringResource(R.string.minutes_short, m)
        m == 0 -> stringResource(R.string.hours_short, h)
        else -> stringResource(R.string.hours_minutes_short, h, m)
    }
}

@Composable
fun servingsLabel(n: Int): String = pluralStringResource(R.plurals.meals_summary_servings, n, n)
