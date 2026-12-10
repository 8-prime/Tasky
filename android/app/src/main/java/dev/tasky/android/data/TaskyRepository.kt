package dev.tasky.android.data

import dev.tasky.android.data.db.ContributionRow
import dev.tasky.android.data.db.ExpenseLineRow
import dev.tasky.android.data.db.ExpenseRow
import dev.tasky.android.data.db.MealIngredientRow
import dev.tasky.android.data.db.MealRow
import dev.tasky.android.data.db.PlanEntryRow
import dev.tasky.android.data.db.SyncStateRow
import dev.tasky.android.data.db.courseList
import dev.tasky.android.data.db.dietList
import dev.tasky.android.data.db.mealSlotOf
import dev.tasky.android.data.db.recipeDifficulty
import dev.tasky.android.data.db.stepList
import dev.tasky.android.data.db.tagList
import dev.tasky.android.domain.CategoryIndex
import dev.tasky.android.domain.ExpenseLines
import dev.tasky.android.domain.LineInput
import dev.tasky.android.domain.LineValues
import dev.tasky.android.domain.ProposedContribution
import dev.tasky.android.domain.RecipeImport
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LocalStore
import dev.tasky.android.sync.Uuids
import dev.tasky.android.sync.normalizeName
import dev.tasky.api.CategoryData
import dev.tasky.api.CategoryField
import dev.tasky.api.ContributionData
import dev.tasky.api.ContributionField
import dev.tasky.api.Diet
import dev.tasky.api.EntityData
import dev.tasky.api.EntityKind
import dev.tasky.api.ExpenseData
import dev.tasky.api.ExpenseField
import dev.tasky.api.ExpenseKind
import dev.tasky.api.ExpenseLineData
import dev.tasky.api.ExpenseLineField
import dev.tasky.api.ItemData
import dev.tasky.api.ItemField
import dev.tasky.api.ListData
import dev.tasky.api.ListEntryData
import dev.tasky.api.ListEntryField
import dev.tasky.api.ListField
import dev.tasky.api.ListKind
import dev.tasky.api.MealData
import dev.tasky.api.MealField
import dev.tasky.api.MealIngredientData
import dev.tasky.api.MealIngredientField
import dev.tasky.api.MealSlot
import dev.tasky.api.Op
import dev.tasky.api.OpAction
import dev.tasky.api.PlanEntryData
import dev.tasky.api.PlanEntryField
import dev.tasky.api.RecipeDifficulty
import dev.tasky.api.RecipeStep
import dev.tasky.api.StoreData
import dev.tasky.api.StoreField
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Every user edit goes through here: it becomes ops that update Room optimistically and land
 * in the outbox (via [LocalStore.commit]), then a sync is requested.
 */
class TaskyRepository(
    private val store: LocalStore,
    private val hlc: Hlc,
    private val onEdit: () -> Unit,
) {
    val queries = store.db.queries()

    private fun op(id: String, action: OpAction) = Op(entity_id = id, hlc = hlc.next(), action = action)

    private suspend fun commit(ops: List<Op>) {
        undoable(ops)
    }

    /** Commits [ops] and returns what undoes them, or null if there was nothing to do. */
    private suspend fun undoable(ops: List<Op>, count: Int = 0, afterUndo: (suspend () -> Unit)? = null): Undo? {
        if (ops.isEmpty()) return null
        val steps = store.commit(ops)
        onEdit()
        return Undo(steps, count, afterUndo)
    }

    /**
     * Reverts a destructive edit. Deleted entities are created again and changed fields get their
     * old values back, all with new clocks, so the undo syncs like any other edit and wins over
     * the delete on every device.
     */
    suspend fun undo(undo: Undo) {
        commit(undo.steps.map { (id, action) -> op(id, action) })
        undo.afterUndo?.invoke()
    }

    /**
     * What undoes a destructive edit: (entity id, action) pairs in the order to apply them.
     * [count] is how many things were removed, for the message.
     */
    class Undo internal constructor(
        internal val steps: List<Pair<String, OpAction>>,
        val count: Int,
        internal val afterUndo: (suspend () -> Unit)?,
    )

    // ---------- items ----------

    /**
     * Finds the catalog item with this name (ignoring case and spaces), or prepares ops creating
     * it. Fills in an unset category/default unit of an existing item.
     */
    private suspend fun resolveItem(name: String, categoryId: String?, defaultUnit: String?): Pair<String, List<Op>> {
        val existing = queries.itemByNormName(normalizeName(name))
        if (existing != null) {
            val ops = buildList {
                if (existing.categoryId == null && categoryId != null) {
                    add(op(existing.id, OpAction.SetItem(ItemField.CategoryId(categoryId))))
                }
                if (existing.defaultUnit.isNullOrBlank() && !defaultUnit.isNullOrBlank()) {
                    add(op(existing.id, OpAction.SetItem(ItemField.DefaultUnit(defaultUnit))))
                }
            }
            return existing.id to ops
        }
        val id = Uuids.v7()
        val data = ItemData(name = name.trim(), default_unit = defaultUnit.clean(), category_id = categoryId)
        return id to listOf(op(id, OpAction.Create(EntityData.Item(data))))
    }

    /** [categoryId] null means automatic (from the name). */
    suspend fun updateItem(id: String, name: String, categoryId: String?, defaultUnit: String?) {
        val cur = store.db.entities().item(id) ?: return
        commit(
            buildList {
                if (name.trim() != cur.name && name.isNotBlank()) add(op(id, OpAction.SetItem(ItemField.Name(name.trim()))))
                if (categoryId != cur.categoryId) add(op(id, OpAction.SetItem(ItemField.CategoryId(categoryId))))
                if (defaultUnit.clean() != cur.defaultUnit) add(op(id, OpAction.SetItem(ItemField.DefaultUnit(defaultUnit.clean()))))
            },
        )
    }

    /** Puts an item in a category by hand, or back to automatic with null. */
    suspend fun setItemCategory(id: String, categoryId: String?) {
        val cur = store.db.entities().item(id) ?: return
        if (categoryId != cur.categoryId) commit(listOf(op(id, OpAction.SetItem(ItemField.CategoryId(categoryId)))))
    }

    // ---------- categories ----------

    suspend fun createCategory(name: String): String {
        val id = Uuids.v7()
        commit(listOf(op(id, OpAction.Create(EntityData.Category(CategoryData(name = name.trim().take(64), key = null))))))
        return id
    }

    suspend fun renameCategory(id: String, name: String) =
        commit(listOf(op(id, OpAction.SetCategory(CategoryField.Name(name.trim().take(64))))))

    /**
     * Deletes a category. Items that were put in it by hand go back to automatic. Store layouts
     * may keep its id; it's skipped when shown and dropped the next time the layout is edited.
     */
    suspend fun deleteCategory(id: String): Undo? = undoable(
        queries.itemsInCategory(id).map { op(it.id, OpAction.SetItem(ItemField.CategoryId(null))) } +
            op(id, OpAction.Delete(EntityKind.Category)),
    )

    // ---------- stores ----------

    /** A new store starts with the default category order (an empty layout). */
    suspend fun createStore(name: String): String {
        val id = Uuids.v7()
        commit(listOf(op(id, OpAction.Create(EntityData.Store(StoreData(name = name.trim(), category_order = emptyList()))))))
        return id
    }

    suspend fun renameStore(id: String, name: String) =
        commit(listOf(op(id, OpAction.SetStore(StoreField.Name(name.trim())))))

    /** Replaces the store's whole category order. */
    suspend fun setStoreOrder(id: String, categoryIds: List<String>) {
        val cur = store.db.entities().store(id) ?: return
        val order = categoryIds.distinct()
        if (order != cur.order) commit(listOf(op(id, OpAction.SetStore(StoreField.CategoryOrder(order)))))
    }

    /**
     * Moves a category [by] places in the store's layout, based on what's stored right now. Saves
     * the whole order, so categories that were only there by default become part of the layout.
     */
    suspend fun moveStoreCategory(storeId: String, categoryId: String, by: Int) {
        val cur = store.db.entities().store(storeId) ?: return
        val order = CategoryIndex(queries.categoriesNow()).ordered(cur).map { it.id }.toMutableList()
        val from = order.indexOf(categoryId)
        val to = from + by
        if (from < 0 || to !in order.indices) return
        order.add(to, order.removeAt(from))
        setStoreOrder(storeId, order)
    }

    suspend fun deleteStore(id: String): Undo? {
        val wasSelected = selectedStoreNow() == id
        val undo = undoable(listOf(op(id, OpAction.Delete(EntityKind.Store)))) { if (wasSelected) selectStore(id) }
        if (wasSelected) selectStore(null)
        return undo
    }

    /** The store this phone is shopping in. Kept on the device only: people may shop in different stores. */
    fun selectedStore(): Flow<String?> = store.db.entities().observeState(KEY_SELECTED_STORE).map { it?.ifEmpty { null } }

    private suspend fun selectedStoreNow(): String? = store.db.entities().state(KEY_SELECTED_STORE)?.ifEmpty { null }

    suspend fun selectStore(id: String?) = store.db.entities().setState(SyncStateRow(KEY_SELECTED_STORE, id.orEmpty()))

    // ---------- lists ----------

    suspend fun createList(name: String, kind: ListKind = ListKind.Grocery): String {
        val id = Uuids.v7()
        commit(listOf(op(id, OpAction.Create(EntityData.List(ListData(name = name.trim(), kind = kind, body = null))))))
        return id
    }

    suspend fun renameList(id: String, name: String) =
        commit(listOf(op(id, OpAction.SetList(ListField.Name(name.trim())))))

    /** Deletes a list together with its contributions and checklist entries. */
    suspend fun deleteList(id: String): Undo? {
        val ops = queries.allContributionsOfList(id).map { op(it.id, OpAction.Delete(EntityKind.Contribution)) } +
            queries.listEntriesNow(id).map { op(it.id, OpAction.Delete(EntityKind.ListEntry)) } +
            op(id, OpAction.Delete(EntityKind.List))
        return undoable(ops)
    }

    // ---------- notes ----------

    /** Saves a note's text (no-op if unchanged). Blank text is stored as null. */
    suspend fun setNoteBody(listId: String, body: String) {
        val cur = store.db.entities().list(listId) ?: return
        val value = body.ifBlank { null }
        if (value != cur.body) commit(listOf(op(listId, OpAction.SetList(ListField.Body(value)))))
    }

    // ---------- checklists ----------

    suspend fun addEntry(listId: String, text: String) {
        val data = ListEntryData(list_id = listId, text = text.trim(), checked = false)
        commit(listOf(op(Uuids.v7(), OpAction.Create(EntityData.ListEntry(data)))))
    }

    suspend fun setEntryChecked(id: String, checked: Boolean) =
        commit(listOf(op(id, OpAction.SetListEntry(ListEntryField.Checked(checked)))))

    suspend fun setEntryText(id: String, text: String) =
        commit(listOf(op(id, OpAction.SetListEntry(ListEntryField.Text(text.trim())))))

    suspend fun deleteEntry(id: String): Undo? = undoable(listOf(op(id, OpAction.Delete(EntityKind.ListEntry))))

    /** "Clear checked" for a checklist: deletes its checked entries. */
    suspend fun clearCheckedEntries(listId: String): Undo? {
        val checked = queries.listEntriesNow(listId).filter { it.checked }
        return undoable(checked.map { op(it.id, OpAction.Delete(EntityKind.ListEntry)) }, count = checked.size)
    }

    /** Adds an item by name to a list (creating the item if needed). Returns the item id. */
    suspend fun addToList(
        listId: String,
        itemName: String,
        amount: Double?,
        unit: String?,
        note: String? = null,
        categoryId: String? = null,
    ): String {
        val (itemId, itemOps) = resolveItem(itemName, categoryId, unit)
        val contribution = ContributionData(
            list_id = listId, item_id = itemId, amount = amount, unit = unit.clean(),
            note = note.clean(), purchased = false, archived = false,
        )
        commit(itemOps + op(Uuids.v7(), OpAction.Create(EntityData.Contribution(contribution))))
        return itemId
    }

    /** Changes the amount, unit and note of one contribution; only changed fields become ops. */
    suspend fun updateContribution(cur: ContributionRow, amount: Double?, unit: String?, note: String?) = commit(
        buildList {
            if (amount != cur.amount) add(op(cur.id, OpAction.SetContribution(ContributionField.Amount(amount))))
            if (unit.clean() != cur.unit) add(op(cur.id, OpAction.SetContribution(ContributionField.Unit(unit.clean()))))
            if (note.clean() != cur.note) add(op(cur.id, OpAction.SetContribution(ContributionField.Note(note.clean()))))
        },
    )

    /** Checks off every currently open contribution of the line. */
    suspend fun checkLine(listId: String, itemId: String) = commit(
        queries.lineContributions(listId, itemId).filter { !it.purchased }
            .map { op(it.id, OpAction.SetContribution(ContributionField.Purchased(true))) },
    )

    /** Unchecks the line's purchased (non-archived) contributions. */
    suspend fun uncheckLine(listId: String, itemId: String) = commit(
        queries.lineContributions(listId, itemId).filter { it.purchased }
            .map { op(it.id, OpAction.SetContribution(ContributionField.Purchased(false))) },
    )

    /** Removes a line: deletes all of its active contributions. */
    suspend fun removeLine(listId: String, itemId: String): Undo? = undoable(
        queries.lineContributions(listId, itemId).map { op(it.id, OpAction.Delete(EntityKind.Contribution)) },
    )

    /** Archives all purchased contributions of the list. [Undo.count] is the number of lines. */
    suspend fun clearChecked(listId: String): Undo? {
        val purchased = queries.activeContributionsNow(listId).filter { it.purchased }
        return undoable(
            purchased.map { op(it.id, OpAction.SetContribution(ContributionField.Archived(true))) },
            count = purchased.distinctBy { it.itemId }.size,
        )
    }

    // ---------- meals ----------

    /** Everything the meal editor sets. Lists are stored as given (clean them first). */
    data class MealInput(
        val name: String,
        val defaultServings: Int,
        val notes: String? = null,
        val url: String? = null,
        val steps: List<RecipeStep> = emptyList(),
        val prepMinutes: Int? = null,
        val cookMinutes: Int? = null,
        val imageUrl: String? = null,
        val tags: List<String> = emptyList(),
        val course: List<String> = emptyList(),
        val cuisine: String? = null,
        val diets: List<Diet> = emptyList(),
        val difficulty: RecipeDifficulty? = null,
    ) {
        internal fun cleaned() = copy(
            name = name.trim(), notes = notes.clean(), url = url.clean(), imageUrl = imageUrl.clean(), cuisine = cuisine.clean(),
            steps = steps.mapNotNull { st -> st.text.trim().takeIf { it.isNotEmpty() }?.let { RecipeStep(it, st.section.clean()) } },
            // The order of diets carries no meaning; keep them in the enum's order.
            diets = diets.distinct().sortedBy { it.ordinal },
        )
    }

    suspend fun createMeal(name: String, defaultServings: Int, notes: String?, url: String?): String =
        createMeal(MealInput(name, defaultServings, notes, url))

    suspend fun createMeal(input: MealInput): String = createMeal(input, emptyList())

    /** One ingredient to create with a new meal (see [createMeal] with ingredients). */
    data class IngredientInput(
        val itemName: String,
        val amount: Double?,
        val unit: String?,
        val note: String?,
        val section: String?,
    )

    /**
     * Creates a meal and its ingredients in one batch (an imported recipe). Item names are
     * matched like [addIngredient] does; a new item used by several lines is created once.
     */
    suspend fun createMeal(input: MealInput, ingredients: List<IngredientInput>): String {
        val id = Uuids.v7()
        val i = input.cleaned()
        val data = MealData(
            name = i.name, default_servings = i.defaultServings, notes = i.notes, url = i.url, steps = i.steps,
            prep_minutes = i.prepMinutes, cook_minutes = i.cookMinutes, image_url = i.imageUrl, tags = i.tags,
            course = i.course, cuisine = i.cuisine, diets = i.diets, difficulty = i.difficulty,
        )
        val ops = mutableListOf(op(id, OpAction.Create(EntityData.Meal(data))))
        val resolved = HashMap<String, String>()
        for (ing in ingredients) {
            val norm = normalizeName(ing.itemName)
            if (norm.isEmpty()) continue
            val itemId = resolved[norm] ?: resolveItem(ing.itemName, null, ing.unit).let { (itemId, itemOps) ->
                ops += itemOps
                resolved[norm] = itemId
                itemId
            }
            val ingredient = MealIngredientData(
                meal_id = id, item_id = itemId, amount = ing.amount, unit = ing.unit.clean(), note = ing.note.clean(),
                section = ing.section.clean(),
            )
            ops += op(Uuids.v7(), OpAction.Create(EntityData.MealIngredient(ingredient)))
        }
        commit(ops)
        return id
    }

    /** Meals whose link points at the same page as [url] (for "already imported"). */
    suspend fun mealsWithUrl(url: String): List<MealRow> =
        queries.mealsNow().filter { RecipeImport.sameUrl(it.url, url) }

    /** Changes the basic fields only; the recipe stays as it is. */
    suspend fun updateMeal(cur: MealRow, name: String, defaultServings: Int, notes: String?, url: String?) =
        updateMeal(
            cur,
            MealInput(
                name, defaultServings, notes, url, cur.stepList, cur.prepMinutes, cur.cookMinutes, cur.imageUrl,
                cur.tagList, cur.courseList, cur.cuisine, cur.dietList, cur.recipeDifficulty,
            ),
        )

    /** Sends one `set` op per field that changed, so concurrent edits to other fields survive. */
    suspend fun updateMeal(cur: MealRow, input: MealInput) {
        val i = input.cleaned()
        commit(
            buildList {
                fun set(f: MealField) = add(op(cur.id, OpAction.SetMeal(f)))
                if (i.name != cur.name) set(MealField.Name(i.name))
                if (i.defaultServings != cur.defaultServings) set(MealField.DefaultServings(i.defaultServings))
                if (i.notes != cur.notes) set(MealField.Notes(i.notes))
                if (i.url != cur.url) set(MealField.Url(i.url))
                if (i.steps != cur.stepList) set(MealField.Steps(i.steps))
                if (i.prepMinutes != cur.prepMinutes) set(MealField.PrepMinutes(i.prepMinutes))
                if (i.cookMinutes != cur.cookMinutes) set(MealField.CookMinutes(i.cookMinutes))
                if (i.imageUrl != cur.imageUrl) set(MealField.ImageUrl(i.imageUrl))
                if (i.tags != cur.tagList) set(MealField.Tags(i.tags))
                if (i.course != cur.courseList) set(MealField.Course(i.course))
                if (i.cuisine != cur.cuisine) set(MealField.Cuisine(i.cuisine))
                if (i.diets.toSet() != cur.dietList.toSet()) set(MealField.Diets(i.diets))
                if (i.difficulty != cur.recipeDifficulty) set(MealField.Difficulty(i.difficulty))
            },
        )
    }

    /**
     * Deletes a meal and its ingredients. Plan entries that used it keep its name as free text,
     * so the plan still reads correctly.
     */
    suspend fun deleteMeal(meal: MealRow, planEntriesUsingIt: List<PlanEntryRow>): Undo? {
        val ops = buildList {
            for (e in planEntriesUsingIt) {
                if (e.freeText.isNullOrBlank()) add(op(e.id, OpAction.SetPlanEntry(PlanEntryField.FreeText(meal.name.take(200)))))
                add(op(e.id, OpAction.SetPlanEntry(PlanEntryField.MealId(null))))
            }
            queries.ingredientsNow(meal.id).forEach { add(op(it.id, OpAction.Delete(EntityKind.MealIngredient))) }
            add(op(meal.id, OpAction.Delete(EntityKind.Meal)))
        }
        return undoable(ops)
    }

    suspend fun addIngredient(mealId: String, itemName: String, amount: Double?, unit: String?, note: String?, section: String? = null) {
        val (itemId, itemOps) = resolveItem(itemName, null, unit)
        val data = MealIngredientData(
            meal_id = mealId, item_id = itemId, amount = amount, unit = unit.clean(), note = note.clean(), section = section.clean(),
        )
        commit(itemOps + op(Uuids.v7(), OpAction.Create(EntityData.MealIngredient(data))))
    }

    /** [section] stays as it is when not given. */
    suspend fun updateIngredient(
        cur: MealIngredientRow,
        itemName: String,
        amount: Double?,
        unit: String?,
        note: String?,
        section: String? = cur.section,
    ) {
        val (itemId, itemOps) = resolveItem(itemName, null, unit)
        commit(
            itemOps + buildList {
                if (itemId != cur.itemId) add(op(cur.id, OpAction.SetMealIngredient(MealIngredientField.ItemId(itemId))))
                if (amount != cur.amount) add(op(cur.id, OpAction.SetMealIngredient(MealIngredientField.Amount(amount))))
                if (unit.clean() != cur.unit) add(op(cur.id, OpAction.SetMealIngredient(MealIngredientField.Unit(unit.clean()))))
                if (note.clean() != cur.note) add(op(cur.id, OpAction.SetMealIngredient(MealIngredientField.Note(note.clean()))))
                if (section.clean() != cur.section) add(op(cur.id, OpAction.SetMealIngredient(MealIngredientField.Section(section.clean()))))
            },
        )
    }

    suspend fun deleteIngredient(id: String): Undo? = undoable(listOf(op(id, OpAction.Delete(EntityKind.MealIngredient))))

    // ---------- plan ----------

    data class PlanEntryInput(
        val date: String,
        val slot: MealSlot,
        val ownerUserId: String?,
        val mealId: String?,
        val freeText: String?,
        val servings: Int?,
        val note: String?,
    )

    suspend fun createPlanEntry(input: PlanEntryInput): String {
        val id = Uuids.v7()
        val data = PlanEntryData(
            date = input.date, slot = input.slot, owner_user_id = input.ownerUserId, meal_id = input.mealId,
            free_text = input.freeText.clean(), servings = input.servings, note = input.note.clean(),
        )
        commit(listOf(op(id, OpAction.Create(EntityData.PlanEntry(data)))))
        return id
    }

    suspend fun updatePlanEntry(cur: PlanEntryRow, input: PlanEntryInput) {
        val ops = ArrayList<Op>()
        fun set(f: PlanEntryField) = ops.add(op(cur.id, OpAction.SetPlanEntry(f)))
        if (input.date != cur.date) set(PlanEntryField.Date(input.date))
        if (input.slot != mealSlotOf(cur.slot)) set(PlanEntryField.Slot(input.slot))
        if (input.ownerUserId != cur.ownerUserId) set(PlanEntryField.OwnerUserId(input.ownerUserId))
        // The server validates after every op and an entry needs a meal or a free text, so set
        // the new one before clearing the old one.
        val text = input.freeText.clean()
        if (text != null && text != cur.freeText) set(PlanEntryField.FreeText(text))
        if (input.mealId != null && input.mealId != cur.mealId) set(PlanEntryField.MealId(input.mealId))
        if (text == null && cur.freeText != null) set(PlanEntryField.FreeText(null))
        if (input.mealId == null && cur.mealId != null) set(PlanEntryField.MealId(null))
        if (input.servings != cur.servings) set(PlanEntryField.Servings(input.servings))
        if (input.note.clean() != cur.note) set(PlanEntryField.Note(input.note.clean()))
        commit(ops)
    }

    /** Deletes a plan entry and its contributions that aren't purchased yet. */
    suspend fun deletePlanEntry(id: String): Undo? {
        val ops = queries.contributionsOfPlanEntry(id).filter { !it.purchased }
            .map { op(it.id, OpAction.Delete(EntityKind.Contribution)) } +
            op(id, OpAction.Delete(EntityKind.PlanEntry))
        return undoable(ops)
    }

    /** Creates the chosen contributions on a list, with their deterministic IDs. */
    suspend fun addToList(listId: String, proposals: List<ProposedContribution>) = commit(
        proposals.map { p ->
            val data = ContributionData(
                list_id = listId, item_id = p.itemId, amount = p.amount, unit = p.unit.clean(),
                plan_entry_id = p.planEntryId, note = p.note.clean(), purchased = false, archived = false,
            )
            op(p.id, OpAction.Create(EntityData.Contribution(data)))
        },
    )

    // ---------- expenses ----------

    data class ExpenseInput(
        val description: String,
        val amountMinor: Long,
        val currency: String,
        val date: String,
        val paidBy: String,
        val splitAmong: List<String>,
        val category: String? = null,
        val note: String? = null,
        /** The expense's lines in display order (none: an equal split). Null leaves them as they are. Ignored for settlements. */
        val lines: List<LineInput>? = null,
    )

    suspend fun createExpense(input: ExpenseInput, kind: ExpenseKind = ExpenseKind.Expense): String {
        val id = Uuids.v7()
        val data = ExpenseData(
            description = input.description.trim(), amount_minor = input.amountMinor, currency = input.currency,
            date = input.date, paid_by = input.paidBy, split_among = input.splitAmong.distinct(),
            category = input.category.clean(), note = input.note.clean(), kind = kind,
        )
        val ops = arrayListOf(op(id, OpAction.Create(EntityData.Expense(data))))
        if (kind != ExpenseKind.Settlement) {
            ExpenseLines.changes(emptyList(), input.lines.orEmpty()).added.forEach { ops += lineCreate(id, it) }
        }
        commit(ops)
        return id
    }

    /** The lines of an expense as the UI shows them (none for settlements or deleted expenses). */
    suspend fun linesOf(expenseId: String): List<ExpenseLineRow> = queries.linesOfNow(expenseId)

    /** Records that [from] paid [to] back. Balances treat it like an expense [from] paid for [to]. */
    suspend fun recordSettlement(from: String, to: String, amountMinor: Long, currency: String, date: String): String =
        createExpense(ExpenseInput(SETTLEMENT_DESCRIPTION, amountMinor, currency, date, from, listOf(to)), ExpenseKind.Settlement)

    /**
     * Sends only the fields that changed, so concurrent edits to other fields survive. Lines are
     * compared with [baseLines], the lines as the editor opened: one edited, added or removed
     * meanwhile on another device keeps that change unless this edit touched the same field.
     */
    suspend fun updateExpense(cur: ExpenseRow, input: ExpenseInput, baseLines: List<ExpenseLineRow> = emptyList()) {
        if (cur.isSettlement && (input.paidBy != cur.paidBy || input.splitAmong != cur.participants)) {
            // The server validates after every op, and a settlement may never be paid to its own
            // payer. Swapping payer and recipient can't pass through a valid state field by field,
            // so a settlement between different people is replaced instead.
            commit(listOf(op(cur.id, OpAction.Delete(EntityKind.Expense))))
            createExpense(input.copy(description = cur.description), ExpenseKind.Settlement)
            return
        }
        val ops = ArrayList<Op>()
        fun set(f: ExpenseField) = ops.add(op(cur.id, OpAction.SetExpense(f)))
        if (input.description.trim() != cur.description) set(ExpenseField.Description(input.description.trim()))
        if (input.amountMinor != cur.amountMinor) set(ExpenseField.AmountMinor(input.amountMinor))
        if (input.currency != cur.currency) set(ExpenseField.Currency(input.currency))
        if (input.date != cur.date) set(ExpenseField.Date(input.date))
        if (input.paidBy != cur.paidBy) set(ExpenseField.PaidBy(input.paidBy))
        val split = input.splitAmong.distinct()
        if (split.toSet() != cur.participants.toSet()) set(ExpenseField.SplitAmong(split))
        if (input.category.clean() != cur.category) set(ExpenseField.Category(input.category.clean()))
        if (input.note.clean() != cur.note) set(ExpenseField.Note(input.note.clean()))
        if (!cur.isSettlement && input.lines != null) {
            val live = queries.linesOfNow(cur.id).map { it.id }.toSet()
            val changes = ExpenseLines.changes(baseLines, input.lines)
            for (c in changes.changed) {
                if (c.id !in live) continue // deleted meanwhile
                fun setLine(f: ExpenseLineField) = ops.add(op(c.id, OpAction.SetExpenseLine(f)))
                c.name?.let { setLine(ExpenseLineField.Name(it)) }
                c.amountMinor?.let { setLine(ExpenseLineField.AmountMinor(it)) }
                c.splitAmong?.let { setLine(ExpenseLineField.SplitAmong(it)) }
                c.position?.let { setLine(ExpenseLineField.Position(it)) }
            }
            for (id in changes.removed) if (id in live) ops += op(id, OpAction.Delete(EntityKind.ExpenseLine))
            for (l in changes.added) ops += lineCreate(cur.id, l)
        }
        commit(ops)
    }

    private fun lineCreate(expenseId: String, l: LineValues): Op = op(
        Uuids.v7(),
        OpAction.Create(EntityData.ExpenseLine(ExpenseLineData(expenseId, l.name, l.amountMinor, l.splitAmong, l.position))),
    )

    /** Deletes an expense and its lines in one batch; undo brings back the expense first, then its lines. */
    suspend fun deleteExpense(id: String): Undo? {
        val ops = queries.linesOfNow(id).map { op(it.id, OpAction.Delete(EntityKind.ExpenseLine)) } +
            op(id, OpAction.Delete(EntityKind.Expense))
        return undoable(ops)
    }

    /** Contributions (by deterministic id) that already exist locally, in any state. */
    suspend fun existingContributions(ids: List<String>): Set<String> =
        ids.chunked(500).flatMap { queries.existingContributionIds(it) }.toSet()
}

/** Stored on settlements, which the app labels from payer and recipient instead. */
private const val SETTLEMENT_DESCRIPTION = "Settle up"

private const val KEY_SELECTED_STORE = "selected_store"

private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
