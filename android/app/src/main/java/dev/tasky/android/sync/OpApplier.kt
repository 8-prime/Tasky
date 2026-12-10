package dev.tasky.android.sync

import dev.tasky.api.CategoryField
import dev.tasky.api.ContributionField
import dev.tasky.api.EntityData
import dev.tasky.api.EntityKind
import dev.tasky.api.ExpenseField
import dev.tasky.api.ExpenseLineField
import dev.tasky.api.ItemField
import dev.tasky.api.ListEntryField
import dev.tasky.api.ListField
import dev.tasky.api.MealField
import dev.tasky.api.MealIngredientField
import dev.tasky.api.Op
import dev.tasky.api.OpAction
import dev.tasky.api.PlanEntryField
import dev.tasky.api.StoreField
import dev.tasky.android.api.TaskyJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

val EntityData.kind: EntityKind
    get() = when (this) {
        is EntityData.Item -> EntityKind.Item
        is EntityData.List -> EntityKind.List
        is EntityData.Contribution -> EntityKind.Contribution
        is EntityData.Meal -> EntityKind.Meal
        is EntityData.MealIngredient -> EntityKind.MealIngredient
        is EntityData.PlanEntry -> EntityKind.PlanEntry
        is EntityData.ListEntry -> EntityKind.ListEntry
        is EntityData.Expense -> EntityKind.Expense
        is EntityData.Category -> EntityKind.Category
        is EntityData.Store -> EntityKind.Store
        is EntityData.ExpenseLine -> EntityKind.ExpenseLine
    }

val OpAction.kind: EntityKind
    get() = when (this) {
        is OpAction.Create -> value.kind
        is OpAction.Delete -> value
        is OpAction.SetItem -> EntityKind.Item
        is OpAction.SetList -> EntityKind.List
        is OpAction.SetContribution -> EntityKind.Contribution
        is OpAction.SetMeal -> EntityKind.Meal
        is OpAction.SetMealIngredient -> EntityKind.MealIngredient
        is OpAction.SetPlanEntry -> EntityKind.PlanEntry
        is OpAction.SetListEntry -> EntityKind.ListEntry
        is OpAction.SetExpense -> EntityKind.Expense
        is OpAction.SetCategory -> EntityKind.Category
        is OpAction.SetStore -> EntityKind.Store
        is OpAction.SetExpenseLine -> EntityKind.ExpenseLine
    }

/** Same rule as the server: lowercase, trimmed, single-spaced. */
fun normalizeName(name: String): String =
    name.split { it.isWhitespace() }.filter { it.isNotEmpty() }.joinToString(" ").lowercase()

private inline fun String.split(predicate: (Char) -> Boolean): List<String> {
    val out = ArrayList<String>()
    val sb = StringBuilder()
    for (c in this) {
        if (predicate(c)) { out += sb.toString(); sb.clear() } else sb.append(c)
    }
    out += sb.toString()
    return out
}

/**
 * Applies ops to local entity state, the way the server would if they were the newest writes.
 * Used for optimistic edits and to re-apply the pending outbox on top of server state.
 * `null` means the entity doesn't exist (or is deleted).
 */
object OpApplier {
    fun apply(current: EntityData?, action: OpAction, me: String?): EntityData? {
        if (current != null && current.kind != action.kind) return current
        return when (action) {
            is OpAction.Create -> when (val data = action.value) {
                is EntityData.Contribution -> EntityData.Contribution(
                    data.value.copy(purchased_by = if (data.value.purchased) me else null),
                )
                is EntityData.ListEntry -> EntityData.ListEntry(
                    data.value.copy(checked_by = if (data.value.checked) me else null),
                )
                else -> data
            }
            is OpAction.Delete -> null
            else -> current?.let { set(it, action, me) }
        }
    }

    fun materialize(base: EntityData?, ops: List<Op>, me: String?): EntityData? =
        ops.fold(base) { acc, op -> apply(acc, op.action, me) }

    /**
     * The action that undoes [action] on an entity whose visible state before it was [current],
     * or null if there's nothing to restore. Deletes are undone by creating the entity again
     * (existence is a clocked register on the server, so a newer create revives a tombstone),
     * creates by deleting, and a field write by writing the field's old value back.
     */
    fun inverse(current: EntityData?, action: OpAction): OpAction? = when (action) {
        is OpAction.Delete -> current?.let { OpAction.Create(it) }
        is OpAction.Create -> if (current == null) OpAction.Delete(action.value.kind) else OpAction.Create(current)
        else -> current?.takeIf { it.kind == action.kind }?.let { restoreField(it, action) }
    }

    /**
     * Same field as [action], with its value taken from [current]. Done on the wire format (a
     * field's tag equals the data field's name), so new fields need no code here.
     */
    private fun restoreField(current: EntityData, action: OpAction): OpAction {
        val op = withDefaults.encodeToJsonElement(OpAction.serializer(), action).jsonObject
        val field = op.getValue("value").jsonObject
        val name = field.getValue("type").jsonPrimitive.content
        val data = withDefaults.encodeToJsonElement(EntityData.serializer(), current).jsonObject.getValue("value").jsonObject
        val restored = JsonObject(field + ("value" to (data[name] ?: JsonNull)))
        return withDefaults.decodeFromJsonElement(OpAction.serializer(), JsonObject(op + ("value" to restored)))
    }

    /** Fields equal to their default must still be there to be read back. */
    private val withDefaults = Json(TaskyJson) { encodeDefaults = true }

    private fun set(cur: EntityData, action: OpAction, me: String?): EntityData = when {
        cur is EntityData.Item && action is OpAction.SetItem -> EntityData.Item(
            when (val f = action.value) {
                is ItemField.Name -> cur.value.copy(name = f.value)
                is ItemField.Category -> cur.value.copy(category = f.value)
                is ItemField.DefaultUnit -> cur.value.copy(default_unit = f.value)
                is ItemField.CategoryId -> cur.value.copy(category_id = f.value)
            },
        )
        cur is EntityData.Category && action is OpAction.SetCategory -> EntityData.Category(
            when (val f = action.value) {
                is CategoryField.Name -> cur.value.copy(name = f.value)
            },
        )
        cur is EntityData.Store && action is OpAction.SetStore -> EntityData.Store(
            when (val f = action.value) {
                is StoreField.Name -> cur.value.copy(name = f.value)
                is StoreField.CategoryOrder -> cur.value.copy(category_order = f.value)
            },
        )
        cur is EntityData.List && action is OpAction.SetList -> EntityData.List(
            when (val f = action.value) {
                is ListField.Name -> cur.value.copy(name = f.value)
                is ListField.Body -> cur.value.copy(body = f.value)
            },
        )
        cur is EntityData.ListEntry && action is OpAction.SetListEntry -> EntityData.ListEntry(
            when (val f = action.value) {
                is ListEntryField.ListId -> cur.value.copy(list_id = f.value)
                is ListEntryField.Text -> cur.value.copy(text = f.value)
                is ListEntryField.Checked -> cur.value.copy(checked = f.value, checked_by = if (f.value) me else null)
            },
        )
        cur is EntityData.Contribution && action is OpAction.SetContribution -> EntityData.Contribution(
            when (val f = action.value) {
                is ContributionField.ListId -> cur.value.copy(list_id = f.value)
                is ContributionField.Amount -> cur.value.copy(amount = f.value)
                is ContributionField.Unit -> cur.value.copy(unit = f.value)
                is ContributionField.Note -> cur.value.copy(note = f.value)
                is ContributionField.Purchased ->
                    cur.value.copy(purchased = f.value, purchased_by = if (f.value) me else null)
                is ContributionField.Archived -> cur.value.copy(archived = f.value)
            },
        )
        cur is EntityData.Meal && action is OpAction.SetMeal -> EntityData.Meal(
            when (val f = action.value) {
                is MealField.Name -> cur.value.copy(name = f.value)
                is MealField.DefaultServings -> cur.value.copy(default_servings = f.value)
                is MealField.Notes -> cur.value.copy(notes = f.value)
                is MealField.Url -> cur.value.copy(url = f.value)
                is MealField.Steps -> cur.value.copy(steps = f.value)
                is MealField.PrepMinutes -> cur.value.copy(prep_minutes = f.value)
                is MealField.CookMinutes -> cur.value.copy(cook_minutes = f.value)
                is MealField.ImageUrl -> cur.value.copy(image_url = f.value)
                is MealField.Tags -> cur.value.copy(tags = f.value)
                is MealField.Course -> cur.value.copy(course = f.value)
                is MealField.Cuisine -> cur.value.copy(cuisine = f.value)
                is MealField.Diets -> cur.value.copy(diets = f.value)
                is MealField.Difficulty -> cur.value.copy(difficulty = f.value)
            },
        )
        cur is EntityData.MealIngredient && action is OpAction.SetMealIngredient -> EntityData.MealIngredient(
            when (val f = action.value) {
                is MealIngredientField.ItemId -> cur.value.copy(item_id = f.value)
                is MealIngredientField.Amount -> cur.value.copy(amount = f.value)
                is MealIngredientField.Unit -> cur.value.copy(unit = f.value)
                is MealIngredientField.Note -> cur.value.copy(note = f.value)
                is MealIngredientField.Section -> cur.value.copy(section = f.value)
            },
        )
        cur is EntityData.PlanEntry && action is OpAction.SetPlanEntry -> EntityData.PlanEntry(
            when (val f = action.value) {
                is PlanEntryField.Date -> cur.value.copy(date = f.value)
                is PlanEntryField.Slot -> cur.value.copy(slot = f.value)
                is PlanEntryField.OwnerUserId -> cur.value.copy(owner_user_id = f.value)
                is PlanEntryField.MealId -> cur.value.copy(meal_id = f.value)
                is PlanEntryField.FreeText -> cur.value.copy(free_text = f.value)
                is PlanEntryField.Servings -> cur.value.copy(servings = f.value)
                is PlanEntryField.Note -> cur.value.copy(note = f.value)
            },
        )
        cur is EntityData.Expense && action is OpAction.SetExpense -> EntityData.Expense(
            when (val f = action.value) {
                is ExpenseField.Description -> cur.value.copy(description = f.value)
                is ExpenseField.AmountMinor -> cur.value.copy(amount_minor = f.value)
                is ExpenseField.Currency -> cur.value.copy(currency = f.value)
                is ExpenseField.Date -> cur.value.copy(date = f.value)
                is ExpenseField.PaidBy -> cur.value.copy(paid_by = f.value)
                is ExpenseField.SplitAmong -> cur.value.copy(split_among = f.value)
                is ExpenseField.Category -> cur.value.copy(category = f.value)
                is ExpenseField.Note -> cur.value.copy(note = f.value)
            },
        )
        cur is EntityData.ExpenseLine && action is OpAction.SetExpenseLine -> EntityData.ExpenseLine(
            when (val f = action.value) {
                is ExpenseLineField.Name -> cur.value.copy(name = f.value)
                is ExpenseLineField.AmountMinor -> cur.value.copy(amount_minor = f.value)
                is ExpenseLineField.SplitAmong -> cur.value.copy(split_among = f.value)
                is ExpenseLineField.Position -> cur.value.copy(position = f.value)
            },
        )
        else -> cur
    }

    /**
     * Rewrites an op so it no longer mentions a merged item ID ([alias] → [target]).
     * The server does the same mapping, so this only keeps local replays consistent.
     */
    fun remapItem(op: Op, alias: String, target: String): Op {
        val id = if (op.entity_id == alias && op.action.kind == dev.tasky.api.EntityKind.Item) target else op.entity_id
        val action = when (val a = op.action) {
            is OpAction.Create -> when (val d = a.value) {
                is EntityData.Contribution ->
                    if (d.value.item_id == alias) OpAction.Create(EntityData.Contribution(d.value.copy(item_id = target))) else a
                is EntityData.MealIngredient ->
                    if (d.value.item_id == alias) OpAction.Create(EntityData.MealIngredient(d.value.copy(item_id = target))) else a
                else -> a
            }
            is OpAction.SetMealIngredient -> {
                val f = a.value
                if (f is MealIngredientField.ItemId && f.value == alias) OpAction.SetMealIngredient(MealIngredientField.ItemId(target)) else a
            }
            else -> a
        }
        return if (id == op.entity_id && action === op.action) op else op.copy(entity_id = id, action = action)
    }
}
