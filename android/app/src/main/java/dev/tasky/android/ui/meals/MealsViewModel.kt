package dev.tasky.android.ui.meals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.tasky.android.data.MealSharing
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.ItemRow
import dev.tasky.android.data.db.ListRow
import dev.tasky.android.data.db.MealIngredientRow
import dev.tasky.android.data.db.MealRow
import dev.tasky.android.domain.MealCatalog
import dev.tasky.android.domain.MealFacets
import dev.tasky.android.domain.MealFacts
import dev.tasky.android.domain.MealFilter
import dev.tasky.android.domain.MealPlanning
import dev.tasky.android.domain.ProposedContribution
import dev.tasky.android.domain.MealSort
import dev.tasky.android.ui.UndoController
import dev.tasky.android.ui.UndoMessage
import dev.tasky.android.ui.list.DEFAULT_LIST_NAME
import dev.tasky.android.ui.plan.ProposalRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

/** What the catalog's add-to-list dialog shows for one meal. */
data class AddToListContent(val mealName: String, val lists: List<ListRow>, val rows: List<ProposalRow>)

/** A meal in the catalog grid. */
data class MealCard(val meal: MealRow, val facts: MealFacts)

data class CatalogState(
    /** Null while loading. */
    val cards: List<MealCard>? = null,
    /** Meals in the catalog before filtering. */
    val total: Int = 0,
    val filter: MealFilter = MealFilter(),
    val sort: MealSort = MealSort.Name,
    val facets: MealFacets = MealFacets(emptyList(), emptyList(), emptyList()),
    /** Items used as an ingredient somewhere, for the ingredient filter. */
    val ingredientItems: List<ItemRow> = emptyList(),
    val itemNames: Map<String, String> = emptyMap(),
)

/**
 * The Meals tab. The filter lives here (not on disk), so it survives rotation and tab switches
 * but starts empty in a new session.
 */
class MealsViewModel(
    private val repo: TaskyRepository,
    private val today: () -> LocalDate = LocalDate::now,
    private val sharing: MealSharing? = null,
) : ViewModel() {
    private val q = repo.queries
    private val filter = MutableStateFlow(MealFilter())
    private val sort = MutableStateFlow(MealSort.Name)

    private val facts = combine(q.meals(), q.allIngredients(), q.items(), q.mealPlanEntries()) { meals, ings, items, entries ->
        val names = items.associate { it.id to it.name }
        val used = ings.map { it.itemId }.toSet()
        Triple(
            meals.associateBy { it.id },
            MealCatalog.facts(meals, ings, names, entries, today()),
            items.filter { it.id in used } to names,
        )
    }

    val state: StateFlow<CatalogState> = combine(facts, filter, sort) { (meals, all, items), f, s ->
        CatalogState(
            cards = MealCatalog.apply(all, f, s, today()).map { MealCard(meals.getValue(it.id), it) },
            total = all.size,
            filter = f,
            sort = s,
            facets = MealCatalog.facets(all),
            ingredientItems = items.first,
            itemNames = items.second,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CatalogState())

    /** Adding a shared recipe needs the server; previews and tests have none. */
    val canRedeem: Boolean get() = sharing != null
    private val _redeem = MutableStateFlow<RedeemState?>(null)
    /** The "Add a shared recipe" dialog, or null when it is closed. */
    val redeem: StateFlow<RedeemState?> = _redeem.asStateFlow()

    fun startRedeem() { _redeem.value = RedeemState() }
    fun dismissRedeem() { if (_redeem.value?.busy != true) _redeem.value = null }

    /** Has the server copy the shared meal here, then opens the copy with [onAdded]. */
    fun redeem(code: String, onAdded: (String) -> Unit) {
        val s = sharing ?: return
        _redeem.value = RedeemState(busy = true)
        viewModelScope.launch {
            try {
                val copy = s.redeem(code)
                _redeem.value = null
                onAdded(copy.meal_id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _redeem.value = RedeemState(error = e)
            }
        }
    }

    fun setQuery(query: String) = filter.update { it.copy(query = query) }
    fun setSort(s: MealSort) { sort.value = s }
    fun update(change: (MealFilter) -> MealFilter) = filter.update(change)
    fun clearFilters() = filter.update { it.clearedChips() }

    /**
     * The add-to-list checklist for [meal] at its default servings, straight from the catalog
     * without a plan entry (#17). Like the meal page, the contributions get new ids. The lists are
     * loaded here too, so the dialog can preselect the default one when it opens.
     */
    suspend fun addToListDialog(meal: MealRow): AddToListContent {
        val items = q.itemsNow().associateBy { it.id }
        val ings = q.ingredientsNow(meal.id).sortedBy { it.id }
        val rows = MealPlanning.proposeMeal(meal, ings, items, meal.defaultServings, null).map { ProposalRow(it, false) }
        val lists = q.lists().first().filter { it.isGrocery }
            .sortedWith(compareBy({ !it.name.equals(DEFAULT_LIST_NAME, true) }, { it.name.lowercase() }))
        return AddToListContent(meal.name, lists, rows)
    }

    suspend fun addToList(listId: String, proposals: List<ProposedContribution>) = repo.addToList(listId, proposals)
}

data class IngredientLine(val row: MealIngredientRow, val itemName: String)

data class MealEditState(
    val mealId: String? = null,
    /** Null while loading or for a new meal. */
    val meal: MealRow? = null,
    /** True once a meal that existed was deleted (by us or someone else). */
    val gone: Boolean = false,
    val ingredients: List<IngredientLine> = emptyList(),
    val items: List<ItemRow> = emptyList(),
    /** Cuisines and tags used in the catalog, for suggestions. */
    val cuisines: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MealEditViewModel(
    private val repo: TaskyRepository,
    initialId: String?,
    private val undo: UndoController = UndoController(repo),
) : ViewModel() {
    private val q = repo.queries
    private val mealId = MutableStateFlow(initialId)
    private var seen = false

    val state: StateFlow<MealEditState> = mealId.flatMapLatest { id ->
        val catalog = q.meals().map { meals ->
            val facts = MealCatalog.facts(meals, emptyList(), emptyMap(), emptyList(), LocalDate.now())
            MealCatalog.facets(facts)
        }
        if (id == null) {
            combine(q.items(), catalog) { items, facets ->
                MealEditState(items = items, cuisines = facets.cuisines, tags = facets.tags)
            }
        } else {
            combine(q.meal(id), q.ingredients(id), q.items(), catalog) { meal, ings, items, facets ->
                if (meal != null) seen = true
                val names = items.associate { it.id to it.name }
                MealEditState(
                    mealId = id,
                    meal = meal,
                    gone = meal == null && seen,
                    // Ids are UUIDv7, so this is the order they were added in.
                    ingredients = ings.sortedBy { it.id }.map { IngredientLine(it, names[it.itemId] ?: "?") },
                    items = items,
                    cuisines = facets.cuisines,
                    tags = facets.tags,
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MealEditState(mealId = initialId))

    fun save(input: TaskyRepository.MealInput) = viewModelScope.launch {
        val cur = state.value.meal
        if (cur == null) {
            mealId.value = repo.createMeal(input)
        } else {
            repo.updateMeal(cur, input)
        }
    }

    fun delete() = viewModelScope.launch {
        val meal = state.value.meal ?: return@launch
        undo.offer(UndoMessage.deleted(meal.name), repo.deleteMeal(meal, q.planEntriesForMeal(meal.id)))
    }

    fun addIngredient(itemName: String, amount: Double?, unit: String?, note: String?, section: String?) = viewModelScope.launch {
        val id = mealId.value ?: return@launch
        repo.addIngredient(id, itemName, amount, unit, note, section)
    }

    fun updateIngredient(row: MealIngredientRow, itemName: String, amount: Double?, unit: String?, note: String?, section: String?) =
        viewModelScope.launch { repo.updateIngredient(row, itemName, amount, unit, note, section) }

    fun deleteIngredient(line: IngredientLine) = viewModelScope.launch {
        undo.offer(UndoMessage.deleted(line.itemName), repo.deleteIngredient(line.row.id))
    }
}
