package dev.tasky.android.ui.cooking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.tasky.android.cooking.CookingTimers
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.MealRow
import dev.tasky.android.data.db.stepList
import dev.tasky.android.domain.CookingRef
import dev.tasky.android.domain.Section
import dev.tasky.android.domain.StepDuration
import dev.tasky.android.domain.StepIngredientCandidate
import dev.tasky.android.domain.StepIngredients
import dev.tasky.android.domain.StepSplitter
import dev.tasky.android.domain.StepTimers
import dev.tasky.android.ui.meals.MealPageState
import dev.tasky.android.ui.meals.ScaledIngredient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * One page of cooking mode: a recipe step, or one part of a long step split for display.
 * [number] counts recipe steps from 1; [part] counts parts from 1 (of [parts]).
 */
data class CookStep(
    val number: Int,
    val part: Int,
    val parts: Int,
    val section: String?,
    val text: String,
    /** The ingredients this text mentions, scaled, in order of mention. */
    val ingredients: List<ScaledIngredient>,
    val durations: List<StepDuration>,
)

data class CookingState(
    val meal: MealRow? = null,
    val servings: Int = 1,
    /** All ingredients, scaled and grouped, for the gather screen. */
    val sections: List<Section<ScaledIngredient>> = emptyList(),
    val steps: List<CookStep> = emptyList(),
    /** Recipe steps (not pages): the "of 9" in "Step 3 of 9". */
    val stepCount: Int = 0,
    /** Ingredient ids ticked off on the gather screen (local only). */
    val ticked: Set<String> = emptySet(),
) {
    val loaded: Boolean get() = meal != null
}

class CookingViewModel(
    repo: TaskyRepository,
    val timers: CookingTimers,
    private val mealId: String,
    private val planEntryId: String?,
    /** From the meal page; 0 means the meal's own servings. */
    private val servings: Int,
) : ViewModel() {
    private val q = repo.queries
    private val ticked = MutableStateFlow<Set<String>>(emptySet())

    val state: StateFlow<CookingState> =
        combine(q.meal(mealId), q.ingredients(mealId), q.items(), ticked) { meal, ings, items, tick ->
            if (meal == null) return@combine CookingState()
            val page = MealPageState(meal = meal, ingredients = ings, items = items.associateBy { it.id }, chosenServings = servings.takeIf { it > 0 })
            val sections = page.sections
            val all = sections.flatMap { it.entries }
            val candidates = all.map { StepIngredientCandidate(it.row.id, it.itemName, it.row.section) }
            val byId = all.associateBy { it.row.id }
            val recipe = meal.stepList
            val steps = recipe.flatMapIndexed { i, step ->
                val section = step.section?.trim()?.ifEmpty { null }
                val parts = StepSplitter.split(step.text)
                parts.mapIndexed { p, text ->
                    CookStep(
                        number = i + 1,
                        part = p + 1,
                        parts = parts.size,
                        section = section,
                        text = text,
                        ingredients = StepIngredients.match(text, candidates, section).mapNotNull(byId::get),
                        durations = StepTimers.detect(text),
                    )
                }
            }
            CookingState(meal, page.servings, sections, steps, recipe.size, tick)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CookingState())

    fun toggle(ingredientId: String) {
        ticked.value = ticked.value.let { if (ingredientId in it) it - ingredientId else it + ingredientId }
    }

    /** Starts a timer for [duration]; an unnamed one gets [fallbackName] (e.g. "Step 3"). */
    fun startTimer(duration: StepDuration, fallbackName: String): String =
        timers.start(duration.name.ifBlank { fallbackName }, duration.seconds, CookingRef(mealId, planEntryId, state.value.servings))
}
