package dev.tasky.android.ui.meals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.tasky.android.data.MealSharing
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.ItemRow
import dev.tasky.android.data.db.ListRow
import dev.tasky.android.data.db.MealIngredientRow
import dev.tasky.android.data.db.MealRow
import dev.tasky.android.data.db.MemberRow
import dev.tasky.android.data.db.PlanEntryRow
import dev.tasky.android.domain.MealPlanning
import dev.tasky.android.domain.ProposedContribution
import dev.tasky.android.domain.Recipe
import dev.tasky.android.domain.Section
import dev.tasky.android.ui.UndoController
import dev.tasky.android.ui.UndoMessage
import dev.tasky.android.ui.list.DEFAULT_LIST_NAME
import dev.tasky.android.ui.plan.ProposalRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One ingredient line on the meal page, already scaled to the chosen servings. */
data class ScaledIngredient(val row: MealIngredientRow, val itemName: String, val amount: Double?, val unit: String?)

data class MealPageState(
    val meal: MealRow? = null,
    /** True once the meal was there and then deleted (here or elsewhere). */
    val gone: Boolean = false,
    val ingredients: List<MealIngredientRow> = emptyList(),
    val items: Map<String, ItemRow> = emptyMap(),
    /** The plan entry the page was opened from, if any. */
    val planEntry: PlanEntryRow? = null,
    val members: List<MemberRow> = emptyList(),
    val meals: List<MealRow> = emptyList(),
    val lists: List<ListRow> = emptyList(),
    /** Null until the user changes it: then [defaultServings] applies. */
    val chosenServings: Int? = null,
) {
    /** The planned servings when opened from the planner, otherwise the meal's own. */
    val defaultServings: Int
        get() = planEntry?.let { MealPlanning.servings(it, members.size) } ?: meal?.defaultServings ?: 1

    val servings: Int get() = chosenServings ?: defaultServings

    /** Ingredients grouped by section (ungrouped first), in the order they were added, scaled to [servings]. */
    val sections: List<Section<ScaledIngredient>>
        get() {
            val m = meal ?: return emptyList()
            val lines = ingredients.sortedBy { it.id }.map { ing ->
                val item = items[ing.itemId]
                ScaledIngredient(
                    ing, item?.name ?: "?", MealPlanning.scale(ing.amount, servings, m.defaultServings),
                    ing.unit?.takeIf { it.isNotBlank() } ?: item?.defaultUnit,
                )
            }
            return Recipe.groupBySection(lines) { it.row.section }
        }
}

sealed interface PdfExport {
    data object Loading : PdfExport
    class Ready(val bytes: ByteArray) : PdfExport
    class Failed(val error: Exception) : PdfExport
}

class MealPageViewModel(
    private val repo: TaskyRepository,
    private val mealId: String,
    planEntryId: String?,
    private val undo: UndoController = UndoController(repo),
    private val sharing: MealSharing? = null,
) : ViewModel() {
    private val q = repo.queries
    private val chosen = MutableStateFlow<Int?>(null)
    private var seen = false

    private val entry = if (planEntryId == null) flowOf(null) else q.planEntryFlow(planEntryId)
    private val context = combine(q.members(), q.meals(), q.lists()) { members, meals, lists -> Triple(members, meals, lists) }

    val state: StateFlow<MealPageState> =
        combine(q.meal(mealId), q.ingredients(mealId), q.items(), entry, context) { meal, ings, items, e, (members, meals, lists) ->
            if (meal != null) seen = true
            MealPageState(
                meal = meal,
                gone = meal == null && seen,
                ingredients = ings,
                items = items.associateBy { it.id },
                // An entry moved to another meal no longer says anything about this one.
                planEntry = e?.takeIf { it.mealId == mealId },
                members = members,
                meals = meals,
                lists = lists.filter { it.isGrocery }
                    .sortedWith(compareBy({ !it.name.equals(DEFAULT_LIST_NAME, true) }, { it.name.lowercase() })),
            )
        }.combine(chosen) { s, c -> s.copy(chosenServings = c) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MealPageState())

    /** Sharing needs the server; previews and tests have none. */
    val canShare: Boolean get() = sharing != null
    private val _share = MutableStateFlow<ShareCodeState?>(null)
    val share: StateFlow<ShareCodeState?> = _share.asStateFlow()
    private var sharingJob: Job? = null

    /** Asks the server for a share code; [share] shows the dialog. */
    fun share() {
        val s = sharing ?: return
        sharingJob?.cancel()
        _share.value = ShareCodeState.Loading
        sharingJob = viewModelScope.launch {
            _share.value = try {
                ShareCodeState.Ready(s.share(mealId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ShareCodeState.Failed(e)
            }
        }
    }

    fun dismissShare() {
        sharingJob?.cancel()
        _share.value = null
    }

    private val _pdf = MutableStateFlow<PdfExport?>(null)
    /** The PDF export in progress or done; the screen hands a [PdfExport.Ready] to the share sheet. */
    val pdf: StateFlow<PdfExport?> = _pdf.asStateFlow()
    private var pdfJob: Job? = null

    /** Asks the server for the recipe as a PDF, scaled to [servings] (the ones shown). */
    fun exportPdf(servings: Int) {
        val s = sharing ?: return
        if (_pdf.value == PdfExport.Loading) return
        _pdf.value = PdfExport.Loading
        pdfJob = viewModelScope.launch {
            _pdf.value = try {
                PdfExport.Ready(s.pdf(mealId, servings))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PdfExport.Failed(e)
            }
        }
    }

    fun pdfHandled() {
        pdfJob?.cancel()
        _pdf.value = null
    }

    fun setServings(servings: Int) { chosen.value = servings.coerceIn(1, 1000) }

    fun plan(input: TaskyRepository.PlanEntryInput) = viewModelScope.launch { repo.createPlanEntry(input) }

    /**
     * The add-to-list checklist at the chosen servings. From a plan entry the contributions keep
     * the entry's deterministic ids (adding twice does nothing); otherwise they're new ones.
     */
    suspend fun proposals(): List<ProposalRow> {
        val s = state.value
        val meal = s.meal ?: return emptyList()
        val proposals = MealPlanning.proposeMeal(meal, s.ingredients.sortedBy { it.id }, s.items, s.servings, s.planEntry)
        val existing = if (s.planEntry != null) repo.existingContributions(proposals.map { it.id }) else emptySet()
        return proposals.map { ProposalRow(it, it.id in existing) }
    }

    suspend fun addToList(listId: String, proposals: List<ProposedContribution>) = repo.addToList(listId, proposals)

    fun delete() = viewModelScope.launch {
        val meal = state.value.meal ?: return@launch
        undo.offer(UndoMessage.deleted(meal.name), repo.deleteMeal(meal, q.planEntriesForMeal(meal.id)))
    }
}
