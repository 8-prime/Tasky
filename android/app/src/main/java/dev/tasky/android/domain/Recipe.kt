package dev.tasky.android.domain

import dev.tasky.api.RecipeStep

/** Suggested courses (docs/API.md); any other text is allowed too. */
val SUGGESTED_COURSES = listOf("Main", "Side", "Dessert", "Breakfast", "Soup", "Salad", "Snack", "Baking", "Drink")

/** A run of things under one heading; [title] is null for the ungrouped ones. */
data class Section<T>(val title: String?, val entries: List<T>)

/** A step as shown on the meal page: [number] counts through the whole recipe, from 1. */
data class NumberedStep(val number: Int, val text: String)

object Recipe {
    // Never start a character class with ':' (`[:...`): Android's ICU regex reads `[:` as a POSIX
    // class like `[:alpha:]` and throws, while the JVM (unit tests) accepts it. See IcuRegexSafetyTest.
    private val NUMBERING = Regex(
        """^(?:(?:step|schritt)\s*\d+\s*[.:)\-–]?|\d+\s*[.):](?!\d)|[-•*·–](?=\s))\s*""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Splits pasted text into steps: one per non-empty line, without leading numbering such as
     * `1.`, `2)`, `Step 3:` or bullets.
     */
    fun splitPastedSteps(text: String): List<String> =
        text.lines().map { it.trim().replaceFirst(NUMBERING, "").trim() }.filter { it.isNotEmpty() }

    /**
     * Steps grouped by consecutive section (a blank section counts as none), numbered through
     * the whole recipe.
     */
    fun groupSteps(steps: List<RecipeStep>): List<Section<NumberedStep>> {
        val out = mutableListOf<Section<NumberedStep>>()
        steps.forEachIndexed { i, step ->
            val title = step.section?.trim()?.ifEmpty { null }
            val numbered = NumberedStep(i + 1, step.text)
            val last = out.lastOrNull()
            if (last != null && last.title == title) out[out.lastIndex] = last.copy(entries = last.entries + numbered)
            else out += Section(title, listOf(numbered))
        }
        return out
    }

    /**
     * Ingredients grouped by section: the ungrouped ones first, then each section in the order of
     * its first ingredient. Sections match ignoring case and surrounding spaces. Order within a
     * section is kept.
     */
    fun <T> groupBySection(entries: List<T>, section: (T) -> String?): List<Section<T>> {
        val groups = LinkedHashMap<String?, Pair<String?, MutableList<T>>>()
        groups[null] = null to mutableListOf()
        for (e in entries) {
            val title = section(e)?.trim()?.ifEmpty { null }
            val key = title?.let(::fold)
            groups.getOrPut(key) { title to mutableListOf() }.second += e
        }
        return groups.values.filter { it.second.isNotEmpty() }.map { (title, list) -> Section(title, list) }
    }

    /** Distinct sections in use, in first-use order (for suggestions in the editor). */
    fun sections(values: List<String?>): List<String> =
        values.mapNotNull { it?.trim()?.ifEmpty { null } }.distinctBy(::fold)

    /** Moves the entry at [from] to [to] (both clamped into the list). */
    fun <T> move(list: List<T>, from: Int, to: Int): List<T> {
        if (from !in list.indices) return list
        val target = to.coerceIn(0, list.lastIndex)
        if (from == target) return list
        return list.toMutableList().apply { add(target, removeAt(from)) }
    }

    /** Parses a minutes field: blank is null, otherwise 0–100000. */
    fun parseMinutes(text: String): Result<Int?> {
        val t = text.trim()
        if (t.isEmpty()) return Result.success(null)
        val v = t.toIntOrNull() ?: return Result.failure(IllegalArgumentException(t))
        return if (v in 0..100_000) Result.success(v) else Result.failure(IllegalArgumentException(t))
    }

    /** Tags/courses typed as text: trimmed, blank and duplicate (folded) entries dropped. */
    fun cleanList(values: List<String>): List<String> =
        values.map { it.trim().take(64) }.filter { it.isNotEmpty() }.distinctBy(::fold)
}
