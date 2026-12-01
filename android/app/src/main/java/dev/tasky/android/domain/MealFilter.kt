package dev.tasky.android.domain

import dev.tasky.android.data.db.MealIngredientRow
import dev.tasky.android.data.db.MealRow
import dev.tasky.android.data.db.PlanEntryRow
import dev.tasky.android.data.db.courseList
import dev.tasky.android.data.db.dietList
import dev.tasky.android.data.db.recipeDifficulty
import dev.tasky.android.data.db.tagList
import dev.tasky.api.Diet
import dev.tasky.api.RecipeDifficulty
import java.text.Normalizer
import java.time.LocalDate

/*
 * Filtering and sorting of the meal catalog. The semantics are shared with the web client and
 * pinned down by docs/fixtures/meal-filter.json (read by MealFilterFixtureTest); change both
 * together.
 */

/** Lowercase, without diacritics, whitespace collapsed: `"  Crème  Brûlée"` → `"creme brulee"`. */
fun fold(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(COMBINING_MARKS, "")
        .lowercase()
        .split(WHITESPACE).filter { it.isNotEmpty() }.joinToString(" ")

private val COMBINING_MARKS = Regex("\\p{M}+")
private val WHITESPACE = Regex("\\s+")

/** What the catalog knows about one meal, precomputed for filtering. */
data class MealFacts(
    val id: String,
    val name: String,
    val prepMinutes: Int?,
    val cookMinutes: Int?,
    val difficulty: RecipeDifficulty?,
    val course: List<String>,
    val cuisine: String?,
    val diets: List<Diet>,
    val tags: List<String>,
    val ingredientItemIds: Set<String>,
    val ingredientNames: List<String>,
    /** Latest plan entry on or before today; null if never cooked. */
    val lastCooked: LocalDate?,
) {
    /** prep + cook, a missing one counting as 0; null when both are missing. */
    val totalMinutes: Int? get() = if (prepMinutes == null && cookMinutes == null) null else (prepMinutes ?: 0) + (cookMinutes ?: 0)

    /** Creation time from the UUIDv7 id, null for other ids. */
    val createdAtMs: Long? get() = uuidV7Millis(id)

    private val foldedName = fold(name)
    private val foldedIngredients = ingredientNames.map(::fold)

    internal fun matchesQuery(terms: List<String>): Boolean =
        terms.all { t -> foldedName.contains(t) || foldedIngredients.any { it.contains(t) } }

    internal val sortName: String get() = foldedName
}

sealed interface CookedFilter {
    /** No plan entry in the last [weeks] weeks: none dated after `today - 7·weeks days` (never cooked included). */
    data class NotInWeeks(val weeks: Int) : CookedFilter
    data object Never : CookedFilter
}

enum class MealSort { Name, RecentlyAdded, LastCooked, Quickest }

/** The catalog filter. Within a group values are OR-ed, groups are AND-ed. Empty groups don't filter. */
data class MealFilter(
    val query: String = "",
    /** Item ids that must all be ingredients. */
    val includeItems: Set<String> = emptySet(),
    /** Item ids none of which may be an ingredient. */
    val excludeItems: Set<String> = emptySet(),
    val maxMinutes: Int? = null,
    val difficulties: Set<RecipeDifficulty> = emptySet(),
    /** Compared folded (see [fold]). */
    val courses: Set<String> = emptySet(),
    val cuisines: Set<String> = emptySet(),
    val diets: Set<Diet> = emptySet(),
    val tags: Set<String> = emptySet(),
    val cooked: CookedFilter? = null,
) {
    /** Filters shown as chips (everything but the search text). */
    val activeCount: Int
        get() = includeItems.size + excludeItems.size + (if (maxMinutes != null) 1 else 0) + difficulties.size +
            courses.size + cuisines.size + diets.size + tags.size + (if (cooked != null) 1 else 0)

    fun clearedChips(): MealFilter = MealFilter(query = query)
}

/** Values to offer as filter chips: as first spelled in the catalog, one per folded value, sorted. */
data class MealFacets(val courses: List<String>, val cuisines: List<String>, val tags: List<String>)

object MealCatalog {
    val TIME_LIMITS = listOf(20, 30, 45, 60)
    val WEEK_OPTIONS = listOf(2, 4, 8)

    fun facts(
        meals: List<MealRow>,
        ingredients: List<MealIngredientRow>,
        itemNames: Map<String, String>,
        planEntries: List<PlanEntryRow>,
        today: LocalDate,
    ): List<MealFacts> {
        val byMeal = ingredients.groupBy { it.mealId }
        val todayText = today.toString()
        val lastCooked = planEntries.asSequence()
            .filter { it.mealId != null && it.date <= todayText }
            .groupBy({ it.mealId!! }, { it.date })
            .mapValues { (_, dates) -> dates.max() }
        return meals.map { m ->
            val ings = byMeal[m.id].orEmpty()
            MealFacts(
                id = m.id, name = m.name, prepMinutes = m.prepMinutes, cookMinutes = m.cookMinutes,
                difficulty = m.recipeDifficulty, course = m.courseList, cuisine = m.cuisine, diets = m.dietList,
                tags = m.tagList, ingredientItemIds = ings.map { it.itemId }.toSet(),
                ingredientNames = ings.mapNotNull { itemNames[it.itemId] },
                lastCooked = lastCooked[m.id]?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            )
        }
    }

    fun facets(meals: List<MealFacts>): MealFacets {
        fun distinct(values: Sequence<String>): List<String> {
            val seen = LinkedHashMap<String, String>()
            values.map { it.trim() }.filter { it.isNotEmpty() }.forEach { seen.putIfAbsent(fold(it), it) }
            return seen.entries.sortedBy { it.key }.map { it.value }
        }
        return MealFacets(
            courses = distinct(meals.asSequence().flatMap { it.course }),
            cuisines = distinct(meals.asSequence().mapNotNull { it.cuisine }),
            tags = distinct(meals.asSequence().flatMap { it.tags }),
        )
    }

    /** True if a meal marked with [diets] suits [wanted]: vegan is vegetarian, both are pescatarian. */
    fun suits(diets: Collection<Diet>, wanted: Diet): Boolean = when (wanted) {
        Diet.Vegetarian -> Diet.Vegetarian in diets || Diet.Vegan in diets
        Diet.Pescatarian -> Diet.Pescatarian in diets || Diet.Vegetarian in diets || Diet.Vegan in diets
        else -> wanted in diets
    }

    fun matches(m: MealFacts, f: MealFilter, today: LocalDate): Boolean {
        val terms = fold(f.query).split(' ').filter { it.isNotEmpty() }
        if (terms.isNotEmpty() && !m.matchesQuery(terms)) return false
        if (!m.ingredientItemIds.containsAll(f.includeItems)) return false
        if (f.excludeItems.any { it in m.ingredientItemIds }) return false
        f.maxMinutes?.let { max -> val t = m.totalMinutes; if (t == null || t > max) return false }
        if (f.difficulties.isNotEmpty() && m.difficulty !in f.difficulties) return false
        if (!anyFolded(f.courses, m.course)) return false
        if (!anyFolded(f.cuisines, listOfNotNull(m.cuisine))) return false
        if (!anyFolded(f.tags, m.tags)) return false
        if (f.diets.isNotEmpty() && f.diets.none { suits(m.diets, it) }) return false
        when (val c = f.cooked) {
            null -> Unit
            CookedFilter.Never -> if (m.lastCooked != null) return false
            is CookedFilter.NotInWeeks -> {
                val last = m.lastCooked
                if (last != null && last > today.minusDays(7L * c.weeks)) return false
            }
        }
        return true
    }

    private fun anyFolded(wanted: Set<String>, values: List<String>): Boolean {
        if (wanted.isEmpty()) return true
        val w = wanted.map(::fold).toSet()
        return values.any { fold(it) in w }
    }

    /**
     * - Name: A→Z (folded).
     * - RecentlyAdded: newest UUIDv7 first; meals with other ids after them.
     * - LastCooked: most recently cooked first; never cooked after them.
     * - Quickest: smallest total time first; meals without times after them.
     * Ties (and the "after them" groups) by folded name, then id.
     */
    fun sort(meals: List<MealFacts>, sort: MealSort): List<MealFacts> {
        val byName = compareBy<MealFacts>({ it.sortName }, { it.id })
        val cmp: Comparator<MealFacts> = when (sort) {
            MealSort.Name -> byName
            MealSort.RecentlyAdded -> compareBy<MealFacts>({ it.createdAtMs == null }, { -(it.createdAtMs ?: 0) }).then(byName)
            MealSort.LastCooked -> compareBy<MealFacts>({ it.lastCooked == null }, { -(it.lastCooked?.toEpochDay() ?: 0) }).then(byName)
            MealSort.Quickest -> compareBy<MealFacts>({ it.totalMinutes == null }, { it.totalMinutes ?: 0 }).then(byName)
        }
        return meals.sortedWith(cmp)
    }

    fun apply(meals: List<MealFacts>, filter: MealFilter, sort: MealSort, today: LocalDate): List<MealFacts> =
        sort(meals.filter { matches(it, filter, today) }, sort)
}

private val UUID_V7 = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-7[0-9a-fA-F]{3}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/** Milliseconds since the epoch encoded in a UUIDv7 (its first 48 bits), or null for other ids. */
fun uuidV7Millis(id: String): Long? =
    if (!UUID_V7.matches(id)) null else (id.substring(0, 8) + id.substring(9, 13)).toLong(16)
