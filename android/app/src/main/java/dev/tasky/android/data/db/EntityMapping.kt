package dev.tasky.android.data.db

import dev.tasky.android.api.TaskyJson
import dev.tasky.android.sync.normalizeName
import dev.tasky.api.CategoryData
import dev.tasky.api.Diet
import dev.tasky.api.ContributionData
import dev.tasky.api.EntityData
import dev.tasky.api.EntityKind
import dev.tasky.api.ExpenseData
import dev.tasky.api.ExpenseKind
import dev.tasky.api.ExpenseLineData
import dev.tasky.api.ItemData
import dev.tasky.api.ListData
import dev.tasky.api.ListEntryData
import dev.tasky.api.ListKind
import dev.tasky.api.MealData
import dev.tasky.api.MealIngredientData
import dev.tasky.api.MealSlot
import dev.tasky.api.PlanEntryData
import dev.tasky.api.RecipeDifficulty
import dev.tasky.api.RecipeStep
import dev.tasky.api.StoreData
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

fun MealSlot.code(): String = string
fun mealSlotOf(code: String): MealSlot = MealSlot.entries.firstOrNull { it.string == code } ?: MealSlot.Dinner

fun ItemRow.toData() = ItemData(name = name, default_unit = defaultUnit, category_id = categoryId)
fun CategoryRow.toData() = CategoryData(name = name, key = key)
fun StoreRow.toData() = StoreData(name = name, category_order = order)
fun listKindCode(kind: ListKind?): String = kind?.string ?: LIST_GROCERY
fun listKindOf(code: String): ListKind = ListKind.entries.firstOrNull { it.string == code } ?: ListKind.Grocery

fun ListRow.toData() = ListData(name = name, kind = listKindOf(kind), body = body)
fun ListEntryRow.toData() = ListEntryData(list_id = listId, text = text, checked = checked, checked_by = checkedBy)
fun ContributionRow.toData() = ContributionData(
    list_id = listId, item_id = itemId, amount = amount, unit = unit, plan_entry_id = planEntryId,
    note = note, purchased = purchased, purchased_by = purchasedBy, archived = archived,
)
private val StepsJson = ListSerializer(RecipeStep.serializer())
private val StringsJson = ListSerializer(String.serializer())
private val DietsJson = ListSerializer(Diet.serializer())

/** Decodes a JSON list column; a broken value reads as empty rather than crashing the UI. */
private fun <T> decodeList(serializer: KSerializer<List<T>>, text: String): List<T> =
    runCatching { TaskyJson.decodeFromString(serializer, text) }.getOrDefault(emptyList())

val MealRow.stepList: List<RecipeStep> get() = decodeList(StepsJson, steps)
val MealRow.tagList: List<String> get() = decodeList(StringsJson, tags)
val MealRow.courseList: List<String> get() = decodeList(StringsJson, course)
val MealRow.dietList: List<Diet> get() = decodeList(DietsJson, diets)
val MealRow.recipeDifficulty: RecipeDifficulty? get() = RecipeDifficulty.entries.firstOrNull { it.string == difficulty }

fun MealRow.toData() = MealData(
    name = name, default_servings = defaultServings, notes = notes, url = url,
    steps = stepList, prep_minutes = prepMinutes, cook_minutes = cookMinutes, image_url = imageUrl,
    tags = tagList, course = courseList, cuisine = cuisine, diets = dietList, difficulty = recipeDifficulty,
)

/** Missing lists (meals from before recipes) are stored as empty ones. */
fun MealData.toRow(id: String) = MealRow(
    id = id, name = name, defaultServings = default_servings, notes = notes, url = url,
    steps = TaskyJson.encodeToString(StepsJson, steps.orEmpty()), prepMinutes = prep_minutes, cookMinutes = cook_minutes,
    imageUrl = image_url, tags = TaskyJson.encodeToString(StringsJson, tags.orEmpty()),
    course = TaskyJson.encodeToString(StringsJson, course.orEmpty()), cuisine = cuisine,
    diets = TaskyJson.encodeToString(DietsJson, diets.orEmpty()), difficulty = difficulty?.string,
)

fun MealIngredientRow.toData() =
    MealIngredientData(meal_id = mealId, item_id = itemId, amount = amount, unit = unit, note = note, section = section)
fun PlanEntryRow.toData() = PlanEntryData(
    date = date, slot = mealSlotOf(slot), owner_user_id = ownerUserId, meal_id = mealId,
    free_text = freeText, servings = servings, note = note,
)

fun expenseKindCode(kind: ExpenseKind?): String = kind?.string ?: EXPENSE_REGULAR
fun expenseKindOf(code: String): ExpenseKind = ExpenseKind.entries.firstOrNull { it.string == code } ?: ExpenseKind.Expense

fun ExpenseRow.toData() = ExpenseData(
    description = description, amount_minor = amountMinor, currency = currency, date = date, paid_by = paidBy,
    split_among = participants, category = category, note = note, kind = expenseKindOf(kind),
)

fun ExpenseData.toRow(id: String) = ExpenseRow(
    id = id, description = description, amountMinor = amount_minor, currency = currency, date = date, paidBy = paid_by,
    splitAmong = split_among.joinToString(","), category = category, note = note, kind = expenseKindCode(kind),
)

fun ExpenseLineRow.toData() = ExpenseLineData(
    expense_id = expenseId, name = name, amount_minor = amountMinor, split_among = participants, position = position,
)

fun ExpenseLineData.toRow(id: String) = ExpenseLineRow(
    id = id, expenseId = expense_id, name = name, amountMinor = amount_minor,
    splitAmong = split_among.joinToString(","), position = position,
)

/** Reads the visible state of an entity. */
suspend fun EntityDao.getVisible(kind: EntityKind, id: String): EntityData? = when (kind) {
    EntityKind.Item -> item(id)?.let { EntityData.Item(it.toData()) }
    EntityKind.List -> list(id)?.let { EntityData.List(it.toData()) }
    EntityKind.Contribution -> contribution(id)?.let { EntityData.Contribution(it.toData()) }
    EntityKind.Meal -> meal(id)?.let { EntityData.Meal(it.toData()) }
    EntityKind.MealIngredient -> mealIngredient(id)?.let { EntityData.MealIngredient(it.toData()) }
    EntityKind.PlanEntry -> planEntry(id)?.let { EntityData.PlanEntry(it.toData()) }
    EntityKind.ListEntry -> listEntry(id)?.let { EntityData.ListEntry(it.toData()) }
    EntityKind.Expense -> expense(id)?.let { EntityData.Expense(it.toData()) }
    EntityKind.Category -> category(id)?.let { EntityData.Category(it.toData()) }
    EntityKind.Store -> store(id)?.let { EntityData.Store(it.toData()) }
    EntityKind.ExpenseLine -> expenseLine(id)?.let { EntityData.ExpenseLine(it.toData()) }
}

/** Writes the visible state of an entity; `null` removes it. */
suspend fun EntityDao.putVisible(id: String, data: EntityData?) {
    if (data == null) return deleteVisible(id)
    when (data) {
        is EntityData.Item -> data.value.let {
            upsert(ItemRow(id, it.name, normalizeName(it.name), it.default_unit, it.category_id))
        }
        is EntityData.List -> data.value.let { upsert(ListRow(id, it.name, listKindCode(it.kind), it.body)) }
        is EntityData.ListEntry -> data.value.let { upsert(ListEntryRow(id, it.list_id, it.text, it.checked, it.checked_by)) }
        is EntityData.Contribution -> data.value.let {
            upsert(ContributionRow(id, it.list_id, it.item_id, it.amount, it.unit, it.plan_entry_id, it.note, it.purchased, it.purchased_by, it.archived))
        }
        is EntityData.Meal -> upsert(data.value.toRow(id))
        is EntityData.MealIngredient -> data.value.let {
            upsert(MealIngredientRow(id, it.meal_id, it.item_id, it.amount, it.unit, it.note, it.section))
        }
        is EntityData.PlanEntry -> data.value.let {
            upsert(PlanEntryRow(id, it.date, it.slot.code(), it.owner_user_id, it.meal_id, it.free_text, it.servings, it.note))
        }
        is EntityData.Expense -> upsert(data.value.toRow(id))
        is EntityData.Category -> data.value.let { upsert(CategoryRow(id, it.name, it.key)) }
        is EntityData.Store -> data.value.let { upsert(StoreRow(id, it.name, it.category_order.joinToString(","))) }
        is EntityData.ExpenseLine -> upsert(data.value.toRow(id))
    }
}

/** IDs are unique across kinds, so removing by id from every table is safe. */
suspend fun EntityDao.deleteVisible(id: String) {
    deleteItem(id)
    deleteList(id)
    deleteContribution(id)
    deleteMeal(id)
    deleteMealIngredient(id)
    deletePlanEntry(id)
    deleteListEntry(id)
    deleteExpense(id)
    deleteCategory(id)
    deleteStore(id)
    deleteExpenseLine(id)
}

suspend fun EntityDao.clearVisible() {
    clearItems()
    clearLists()
    clearContributions()
    clearMeals()
    clearMealIngredients()
    clearPlanEntries()
    clearListEntries()
    clearExpenses()
    clearCategories()
    clearStores()
    clearExpenseLines()
}
