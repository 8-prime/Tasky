package dev.tasky.android.domain

import dev.tasky.android.api.ApiException
import dev.tasky.android.api.IncompatibleVersionException
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.CategoryRow
import dev.tasky.android.data.db.ItemRow
import dev.tasky.android.sync.normalizeName
import dev.tasky.api.Diet
import dev.tasky.api.ErrorCode
import dev.tasky.api.IngredientDraft
import dev.tasky.api.RecipeDraft
import dev.tasky.api.RecipeStep
import java.io.IOException

/**
 * Importing a recipe from a web page (docs/API.md, "Importing recipes"): the server parses the
 * page into a [RecipeDraft], the user reviews it, and the app saves it as a meal with ingredients.
 */
object RecipeImport {
    private val urlPattern = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /**
     * The first http(s) URL in shared text. Browsers sometimes share "Title https://…", and
     * a link at the end of a sentence often has trailing punctuation that isn't part of it.
     */
    fun firstUrl(text: String?): String? {
        val match = urlPattern.find(text ?: return null)?.value ?: return null
        var url = match.trimEnd('.', ',', ';', ':', '!', '?')
        // A closing bracket belongs to the URL only if it opens one too ("…/Foo_(bar)").
        while ((url.endsWith(")") && url.count { it == '(' } < url.count { it == ')' }) ||
            (url.endsWith("]") && url.count { it == '[' } < url.count { it == ']' })
        ) {
            url = url.dropLast(1).trimEnd('.', ',', ';', ':', '!', '?')
        }
        return url.takeIf { it.length > "https://".length }
    }

    /** The recipe link in text shared to the app (or in its subject), or null for text without one. */
    fun sharedUrl(text: String?, subject: String? = null): String? = firstUrl(text) ?: firstUrl(subject)

    /**
     * Whether two links point at the same recipe: ignores the scheme, a leading `www.`, case of
     * the host, a trailing slash and the fragment. (Query strings stay: some sites keep the
     * recipe ID there.)
     */
    fun sameUrl(a: String?, b: String?): Boolean {
        val ka = urlKey(a) ?: return false
        return ka == urlKey(b)
    }

    internal fun urlKey(url: String?): String? {
        val t = url?.trim()?.substringBefore('#')?.takeIf { it.isNotEmpty() } ?: return null
        val noScheme = t.replaceFirst(Regex("^https?://", RegexOption.IGNORE_CASE), "")
        val host = noScheme.substringBefore('/').lowercase().removePrefix("www.")
        val rest = noScheme.substring(noScheme.substringBefore('/').length).trimEnd('/')
        return host + rest
    }

    /** Why parsing failed, for a friendly message. */
    enum class Failure { InvalidUrl, BlockedAddress, FetchFailed, TooLarge, NotHtml, Offline, Unsupported, AppOutdated, Other }

    fun failureOf(e: Throwable): Failure = when (e) {
        is ApiException -> when (e.code) {
            ErrorCode.InvalidUrl -> Failure.InvalidUrl
            ErrorCode.BlockedAddress -> Failure.BlockedAddress
            ErrorCode.FetchFailed -> Failure.FetchFailed
            ErrorCode.TooLarge -> Failure.TooLarge
            ErrorCode.NotHtml -> Failure.NotHtml
            // A server from before recipe import has no such route.
            else -> if (e.status == 404 || e.status == 405) Failure.Unsupported else Failure.Other
        }
        is IncompatibleVersionException -> Failure.AppOutdated
        is IOException -> Failure.Offline
        else -> Failure.Other
    }

    /** One ingredient line of the review screen, as the user has corrected it. */
    data class Line(
        val raw: String,
        val amount: String,
        val unit: String,
        val name: String,
        val note: String?,
        val section: String?,
        /** The server couldn't split the line: the user should look at it. */
        val unparsed: Boolean,
    ) {
        val amountValue: Double? get() = Units.parseAmount(amount)
        val amountValid: Boolean get() = amount.isBlank() || amountValue != null
        val valid: Boolean get() = name.isNotBlank() && amountValid
    }

    fun lineOf(d: IngredientDraft) = Line(
        raw = d.raw,
        amount = d.amount?.let(Units::number).orEmpty(),
        unit = d.unit.orEmpty(),
        name = d.name.trim(),
        note = d.note?.trim()?.takeIf { it.isNotEmpty() },
        section = d.section?.trim()?.takeIf { it.isNotEmpty() },
        unparsed = isUnparsed(d),
    )

    /**
     * A line that couldn't be split keeps its whole text as the name, without an amount. Short
     * lines like "Salt" look the same and are fine; a digit or a long name means something
     * was left unsplit ("1 Handvoll Basilikum").
     */
    internal fun isUnparsed(d: IngredientDraft): Boolean {
        val name = normalizeName(d.name)
        if (name.isEmpty()) return true
        if (d.amount != null || d.unit != null || name != normalizeName(d.raw)) return false
        return name.any { it.isDigit() } || name.split(' ').size > 4
    }

    /** What a line's name stands for in the household catalog. */
    sealed interface Match {
        /** The item that's already there (same name ignoring case and spaces, like adding by hand). */
        data class Existing(val item: ItemRow) : Match
        /** A new item; [category] is what the categorizer picks for it (null: "Other"). */
        data class New(val category: CategoryRow?) : Match
    }

    /** Matches [name] like the repository does when an ingredient is added by hand. */
    fun match(name: String, itemsByNormName: Map<String, ItemRow>, categories: CategoryIndex): Match? {
        val norm = normalizeName(name)
        if (norm.isEmpty()) return null
        return itemsByNormName[norm]?.let { Match.Existing(it) } ?: Match.New(categories.automatic(name))
    }

    /** The editable recipe part of the review screen. Numbers stay text until saved. */
    data class Form(
        val name: String = "",
        val servings: String = "",
        val prep: String = "",
        val cook: String = "",
        val imageUrl: String = "",
        val sourceUrl: String = "",
        val course: List<String> = emptyList(),
        val cuisine: String = "",
        val diets: Set<Diet> = emptySet(),
        val tags: List<String> = emptyList(),
        val steps: List<RecipeStep> = emptyList(),
    ) {
        val servingsValue: Int? get() = servings.trim().toIntOrNull()?.takeIf { it in 1..1000 }
        val valid: Boolean
            get() = name.isNotBlank() && servingsValue != null &&
                Recipe.parseMinutes(prep).isSuccess && Recipe.parseMinutes(cook).isSuccess
    }

    const val DEFAULT_SERVINGS = 2

    fun formOf(d: RecipeDraft) = Form(
        name = d.name.trim().take(200),
        servings = (d.servings?.takeIf { it in 1..1000 } ?: DEFAULT_SERVINGS).toString(),
        prep = d.prep_minutes?.toString().orEmpty(),
        cook = d.cook_minutes?.toString().orEmpty(),
        imageUrl = d.image_url.orEmpty(),
        sourceUrl = d.source_url,
        course = Recipe.cleanList(d.course),
        cuisine = d.cuisine.orEmpty(),
        diets = d.diets.toSet(),
        tags = Recipe.cleanList(d.tags),
        steps = d.steps,
    )

    /** The meal to create from a reviewed form; the link to the page becomes the meal's `url`. */
    fun mealInput(f: Form) = TaskyRepository.MealInput(
        name = f.name,
        defaultServings = f.servingsValue ?: DEFAULT_SERVINGS,
        url = f.sourceUrl,
        steps = f.steps,
        prepMinutes = Recipe.parseMinutes(f.prep).getOrNull(),
        cookMinutes = Recipe.parseMinutes(f.cook).getOrNull(),
        imageUrl = f.imageUrl,
        tags = Recipe.cleanList(f.tags),
        course = Recipe.cleanList(f.course),
        cuisine = f.cuisine,
        diets = f.diets.toList(),
    )

    /** The ingredients to create; lines without a name are skipped. */
    fun ingredientInputs(lines: List<Line>): List<TaskyRepository.IngredientInput> = lines
        .filter { it.name.isNotBlank() }
        .map { TaskyRepository.IngredientInput(it.name, it.amountValue, it.unit, it.note, it.section) }
}
