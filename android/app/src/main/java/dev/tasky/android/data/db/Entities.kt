package dev.tasky.android.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import dev.tasky.android.domain.LineAmount

// Visible state: what the UI reads. Always equals the last known server state (ServerEntityRow)
// with the pending outbox ops applied on top.

@Entity(tableName = "items", indices = [Index("normName")])
data class ItemRow(
    @PrimaryKey val id: String,
    val name: String,
    val normName: String,
    val defaultUnit: String?,
    /** Category chosen by hand; null means automatic (see [dev.tasky.android.domain.Categorizer]). */
    val categoryId: String? = null,
)

/** A section of a shop. [key] names a built-in category (`dairy`), null for ones people added. */
@Entity(tableName = "categories")
data class CategoryRow(
    @PrimaryKey val id: String,
    val name: String,
    val key: String?,
)

/** A shop and the order its categories are laid out in. */
@Entity(tableName = "stores")
data class StoreRow(
    @PrimaryKey val id: String,
    val name: String,
    /** Category ids in walking order, comma-separated (UUIDs never contain commas). */
    val categoryOrder: String,
) {
    val order: List<String> get() = categoryOrder.split(',').filter { it.isNotEmpty() }
}

@Entity(tableName = "lists")
data class ListRow(
    @PrimaryKey val id: String,
    val name: String,
    /** `grocery` / `checklist` / `note` (lists from before list kinds are `grocery`). */
    @ColumnInfo(defaultValue = "grocery") val kind: String = LIST_GROCERY,
    /** Text of a note. */
    val body: String? = null,
) {
    val isGrocery get() = kind == LIST_GROCERY
    val isChecklist get() = kind == LIST_CHECKLIST
    val isNote get() = kind == LIST_NOTE
}

const val LIST_GROCERY = "grocery"
const val LIST_CHECKLIST = "checklist"
const val LIST_NOTE = "note"

/** One line of a checklist. IDs are UUIDv7, so ordering by id is creation order. */
@Entity(tableName = "list_entries", indices = [Index("listId")])
data class ListEntryRow(
    @PrimaryKey val id: String,
    val listId: String,
    val text: String,
    val checked: Boolean,
    val checkedBy: String?,
)

@Entity(tableName = "contributions", indices = [Index("listId", "itemId"), Index("itemId"), Index("planEntryId")])
data class ContributionRow(
    @PrimaryKey val id: String,
    val listId: String,
    val itemId: String,
    val amount: Double?,
    val unit: String?,
    val planEntryId: String?,
    val note: String?,
    val purchased: Boolean,
    val purchasedBy: String?,
    val archived: Boolean,
)

@Entity(tableName = "meals")
data class MealRow(
    @PrimaryKey val id: String,
    val name: String,
    val defaultServings: Int,
    val notes: String?,
    val url: String?,
    /** Recipe steps as `RecipeStep` JSON array. */
    @ColumnInfo(defaultValue = "[]") val steps: String = "[]",
    val prepMinutes: Int? = null,
    val cookMinutes: Int? = null,
    val imageUrl: String? = null,
    /** Free-form tags as a JSON string array (tags may contain commas). */
    @ColumnInfo(defaultValue = "[]") val tags: String = "[]",
    /** Courses as a JSON string array. */
    @ColumnInfo(defaultValue = "[]") val course: String = "[]",
    val cuisine: String? = null,
    /** Diet codes (`vegetarian`, …) as a JSON string array. */
    @ColumnInfo(defaultValue = "[]") val diets: String = "[]",
    /** `easy` / `medium` / `hard` */
    val difficulty: String? = null,
)

@Entity(tableName = "meal_ingredients", indices = [Index("mealId"), Index("itemId")])
data class MealIngredientRow(
    @PrimaryKey val id: String,
    val mealId: String,
    val itemId: String,
    val amount: Double?,
    val unit: String?,
    val note: String?,
    /** Ingredient group, e.g. "Dough". */
    val section: String? = null,
)

@Entity(tableName = "plan_entries", indices = [Index("date")])
data class PlanEntryRow(
    @PrimaryKey val id: String,
    /** `YYYY-MM-DD` */
    val date: String,
    /** `breakfast` / `lunch` / `dinner` */
    val slot: String,
    val ownerUserId: String?,
    val mealId: String?,
    val freeText: String?,
    val servings: Int?,
    val note: String?,
)

/**
 * One entry of the expense book. Money is in minor units of [currency] (cents for EUR).
 * IDs are UUIDv7, so ordering by id within a day is creation order.
 */
@Entity(tableName = "expenses", indices = [Index("date")])
data class ExpenseRow(
    @PrimaryKey val id: String,
    val description: String,
    val amountMinor: Long,
    val currency: String,
    /** `YYYY-MM-DD` */
    val date: String,
    val paidBy: String,
    /** Member ids sharing the cost, comma-separated (UUIDs never contain commas). */
    val splitAmong: String,
    val category: String?,
    val note: String?,
    /** `expense` / `settlement` */
    val kind: String,
) {
    val participants: List<String> get() = splitAmong.split(',').filter { it.isNotEmpty() }
    val isSettlement get() = kind == EXPENSE_SETTLEMENT
}

/**
 * One line of an itemized expense (e.g. one article on a receipt), shared by its own people.
 * Money is in minor units of the expense's currency; negative for returns and discounts.
 * Lines are shown by ascending [position], ties broken by id.
 */
@Entity(tableName = "expense_lines", indices = [Index("expenseId")])
data class ExpenseLineRow(
    @PrimaryKey val id: String,
    val expenseId: String,
    val name: String,
    override val amountMinor: Long,
    /** Member ids sharing this line, comma-separated (UUIDs never contain commas). */
    val splitAmong: String,
    val position: Int,
) : LineAmount {
    override val participants: List<String> get() = splitAmong.split(',').filter { it.isNotEmpty() }
}

const val EXPENSE_REGULAR = "expense"
const val EXPENSE_SETTLEMENT = "settlement"

/** Last state received from the server, as `EntityData` JSON. Tombstones are not kept. */
@Entity(tableName = "server_entities")
data class ServerEntityRow(
    @PrimaryKey val id: String,
    val kind: String,
    val data: String,
)

/** Pending local op (JSON `Op`), oldest first. */
@Entity(tableName = "outbox", indices = [Index("entityId")])
data class OutboxRow(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val entityId: String,
    val op: String,
    /** Part of a sync request whose final page hasn't arrived yet. */
    val inFlight: Boolean = false,
)

/** Household members, cached from `GET /households/{id}`. */
@Entity(tableName = "members")
data class MemberRow(
    @PrimaryKey val userId: String,
    val username: String,
    val displayName: String,
    val role: String,
    val joinedAtMs: Long,
)

@Entity(tableName = "sync_state")
data class SyncStateRow(
    @PrimaryKey val key: String,
    val value: String,
)
