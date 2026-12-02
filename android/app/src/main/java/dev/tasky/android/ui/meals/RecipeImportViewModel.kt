package dev.tasky.android.ui.meals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.tasky.android.api.RecipeApi
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.ItemRow
import dev.tasky.android.data.db.MealRow
import dev.tasky.android.domain.CategoryIndex
import dev.tasky.android.domain.MealCatalog
import dev.tasky.android.domain.RecipeImport
import dev.tasky.api.RecipeDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.LocalDate

/** The review step: the parsed recipe as the user is correcting it. */
data class ImportReview(
    val form: RecipeImport.Form,
    val lines: List<RecipeImport.Line>,
    /** False if the page had no recipe data: only name, image and link were filled in. */
    val recipeFound: Boolean,
)

data class RecipeImportState(
    val url: String = "",
    val loading: Boolean = false,
    val failure: RecipeImport.Failure? = null,
    /** Non-null once a page was parsed and the user went on to review it. */
    val review: ImportReview? = null,
    /** Meals that already link to the parsed page; asks "open existing or import anyway". */
    val duplicates: List<MealRow> = emptyList(),
    val saving: Boolean = false,
    /** Set once the meal was created: the screen opens it. */
    val savedMealId: String? = null,
    /** How each review line matches the catalog (same order as [ImportReview.lines]). */
    val matches: List<RecipeImport.Match?> = emptyList(),
    val items: List<ItemRow> = emptyList(),
    /** Cuisines and tags used in the catalog, for suggestions. */
    val cuisines: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
)

/**
 * Import from URL: parse the page on the server, check for an existing meal with that link,
 * let the user review the draft, then save meal and ingredients in one batch.
 * [api] is null when nobody is signed in.
 */
class RecipeImportViewModel(
    private val repo: TaskyRepository,
    private val api: () -> RecipeApi?,
    initialUrl: String?,
    autoStart: Boolean,
) : ViewModel() {
    private val q = repo.queries
    private val local = MutableStateFlow(RecipeImportState(url = initialUrl.orEmpty()))
    private var pending: RecipeDraft? = null
    private var parseJob: Job? = null

    val state: StateFlow<RecipeImportState> = combine(local, q.items(), q.categories(), q.meals()) { s, items, categories, meals ->
        val byNorm = items.associateBy { it.normName }
        val index = CategoryIndex(categories)
        val facets = MealCatalog.facets(MealCatalog.facts(meals, emptyList(), emptyMap(), emptyList(), LocalDate.now()))
        s.copy(
            matches = s.review?.lines?.map { RecipeImport.match(it.name, byNorm, index) }.orEmpty(),
            items = items,
            cuisines = facets.cuisines,
            tags = facets.tags,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, local.value)

    init {
        if (autoStart && !initialUrl.isNullOrBlank()) parse()
    }

    fun setUrl(url: String) = local.update { it.copy(url = url, failure = null) }

    fun parse() {
        val url = local.value.url.trim()
        if (url.isEmpty()) return
        parseJob?.cancel()
        local.update { it.copy(loading = true, failure = null) }
        parseJob = viewModelScope.launch {
            try {
                val client = api() ?: throw IOException("Not signed in")
                val draft = client.parseRecipe(RecipeImport.firstUrl(url) ?: url)
                val existing = (repo.mealsWithUrl(draft.source_url) + repo.mealsWithUrl(url)).distinctBy { it.id }
                if (existing.isEmpty()) {
                    startReview(draft)
                } else {
                    pending = draft
                    local.update { it.copy(loading = false, duplicates = existing) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                local.update { it.copy(loading = false, failure = RecipeImport.failureOf(e)) }
            }
        }
    }

    /** "Import anyway" after the duplicate warning. */
    fun importAnyway() {
        pending?.let(::startReview)
    }

    /** Closes the duplicate warning without importing. */
    fun dismissDuplicates() {
        pending = null
        local.update { it.copy(duplicates = emptyList()) }
    }

    private fun startReview(draft: RecipeDraft) {
        pending = null
        val review = ImportReview(
            form = RecipeImport.formOf(draft),
            lines = if (draft.recipe_found) draft.ingredients.map(RecipeImport::lineOf) else emptyList(),
            recipeFound = draft.recipe_found,
        )
        local.update { it.copy(loading = false, duplicates = emptyList(), review = review) }
    }

    /** Back from the review to the URL field. */
    fun backToUrl() = local.update { it.copy(review = null) }

    fun updateForm(change: (RecipeImport.Form) -> RecipeImport.Form) =
        local.update { s -> s.copy(review = s.review?.let { it.copy(form = change(it.form)) }) }

    fun updateLine(index: Int, change: (RecipeImport.Line) -> RecipeImport.Line) = local.update { s ->
        s.copy(review = s.review?.let { r -> r.copy(lines = r.lines.mapIndexed { i, l -> if (i == index) change(l) else l }) })
    }

    fun removeLine(index: Int) = local.update { s ->
        s.copy(review = s.review?.let { r -> r.copy(lines = r.lines.filterIndexed { i, _ -> i != index }) })
    }

    val canSave: Boolean
        get() = local.value.review?.let { r -> r.form.valid && r.lines.all { it.valid || it.name.isBlank() } } == true

    fun save() {
        val review = local.value.review ?: return
        if (!canSave || local.value.saving) return
        local.update { it.copy(saving = true) }
        viewModelScope.launch {
            val id = repo.createMeal(RecipeImport.mealInput(review.form), RecipeImport.ingredientInputs(review.lines))
            local.update { it.copy(saving = false, savedMealId = id) }
        }
    }
}
