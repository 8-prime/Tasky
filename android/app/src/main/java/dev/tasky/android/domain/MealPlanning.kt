package dev.tasky.android.domain

import dev.tasky.android.data.db.ItemRow
import dev.tasky.android.data.db.MealIngredientRow
import dev.tasky.android.data.db.MealRow
import dev.tasky.android.data.db.PlanEntryRow
import dev.tasky.android.sync.Uuids
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** A contribution "add to list" would create, shown in the checklist before adding. */
data class ProposedContribution(
    /** Deterministic: uuidv5("<plan_entry_id>:<meal_ingredient_id>"); a new UUIDv7 without a plan entry. */
    val id: String,
    /** Null when added straight from a meal's page, not from the planner. */
    val planEntryId: String?,
    val ingredientId: String,
    val itemId: String,
    val itemName: String,
    val amount: Double?,
    val unit: String?,
    val note: String?,
    val mealName: String,
    val date: String,
)

object MealPlanning {
    fun weekStart(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    fun weekDays(monday: LocalDate): List<LocalDate> = (0L until 7L).map { monday.plusDays(it) }

    /** `servings ?: (household meal ? member count : 1)`. */
    fun servings(entry: PlanEntryRow, memberCount: Int): Int =
        entry.servings ?: if (entry.ownerUserId == null) memberCount.coerceAtLeast(1) else 1

    /**
     * Contributions for the given plan entries: one per ingredient of each entry's meal,
     * scaled by `servings / meal.default_servings`. Entries without a catalog meal add nothing.
     */
    fun propose(
        entries: List<PlanEntryRow>,
        meals: Map<String, MealRow>,
        ingredientsByMeal: Map<String, List<MealIngredientRow>>,
        items: Map<String, ItemRow>,
        memberCount: Int,
    ): List<ProposedContribution> = entries.sortedWith(compareBy({ it.date }, { slotOrder(it.slot) })).flatMap { entry ->
        val meal = entry.mealId?.let(meals::get) ?: return@flatMap emptyList()
        proposeMeal(meal, ingredientsByMeal[meal.id].orEmpty(), items, servings(entry, memberCount), entry)
    }

    /**
     * Contributions for one meal at [servings]. With a [planEntry] the ids are the deterministic
     * ones (adding twice does nothing); without one (straight from the meal's page) they are new.
     */
    fun proposeMeal(
        meal: MealRow,
        ingredients: List<MealIngredientRow>,
        items: Map<String, ItemRow>,
        servings: Int,
        planEntry: PlanEntryRow?,
        today: String = java.time.LocalDate.now().toString(),
    ): List<ProposedContribution> = ingredients.mapNotNull { ing ->
        val item = items[ing.itemId] ?: return@mapNotNull null
        ProposedContribution(
            id = planEntry?.let { Uuids.contributionId(it.id, ing.id) } ?: Uuids.v7(),
            planEntryId = planEntry?.id,
            ingredientId = ing.id,
            itemId = ing.itemId,
            itemName = item.name,
            amount = scale(ing.amount, servings, meal.defaultServings),
            unit = ing.unit?.takeIf { it.isNotBlank() } ?: item.defaultUnit,
            note = ing.note,
            mealName = meal.name,
            date = planEntry?.date ?: today,
        )
    }

    /** An ingredient amount written for [defaultServings], scaled to [servings]. */
    fun scale(amount: Double?, servings: Int, defaultServings: Int): Double? =
        amount?.let { it * servings / defaultServings.coerceAtLeast(1) }

    fun slotOrder(slot: String): Int = when (slot) {
        "breakfast" -> 0
        "lunch" -> 1
        else -> 2
    }
}
