package dev.tasky.android.data.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.DeleteColumn
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.tasky.android.api.TaskyJson
import dev.tasky.android.sync.OpApplier
import dev.tasky.api.EntityData
import dev.tasky.api.Op
import kotlinx.serialization.KSerializer

@Database(
    entities = [
        ItemRow::class, ListRow::class, ContributionRow::class, MealRow::class, MealIngredientRow::class,
        PlanEntryRow::class, ServerEntityRow::class, OutboxRow::class, MemberRow::class, SyncStateRow::class,
        ListEntryRow::class, ExpenseRow::class, CategoryRow::class, StoreRow::class, ExpenseLineRow::class,
    ],
    version = 6,
    exportSchema = true,
    autoMigrations = [
        // 1 → 2: list kinds (lists.kind, lists.body) and checklist entries. Keeps the outbox.
        AutoMigration(from = 1, to = 2),
        // 2 → 3: expenses.
        AutoMigration(from = 2, to = 3),
        // 3 → 4: categories and stores; items reference a category instead of free text.
        AutoMigration(from = 3, to = 4, spec = TaskyDatabase.DropItemCategoryText::class),
        // 4 → 5: recipe fields on meals (API version 3) and ingredient sections.
        AutoMigration(from = 4, to = 5),
        // 5 → 6: expense lines (API version 5), filled from the server state kept since then.
        AutoMigration(from = 5, to = 6, spec = TaskyDatabase.FillExpenseLines::class),
    ],
)
abstract class TaskyDatabase : RoomDatabase() {
    /** The free-text `items.category` is replaced by `items.categoryId` (the server converts the old text). */
    @DeleteColumn(tableName = "items", columnName = "category")
    class DropItemCategoryText : AutoMigrationSpec

    /**
     * Apps from before itemizing already kept the `expense_line`s the server sent in
     * `server_entities` without showing them. They become visible rows here, so balances are
     * right at once, without a full resync. Pending ops for them are applied on top, as usual.
     */
    class FillExpenseLines : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            val stored = ArrayList<Pair<String, EntityData?>>()
            db.query("SELECT id, data FROM server_entities WHERE kind = 'expense_line'").use { c ->
                while (c.moveToNext()) stored += c.getString(0) to decode(EntityData.serializer(), c.getString(1))
            }
            for ((id, base) in stored) {
                val ops = ArrayList<Op>()
                db.query("SELECT op FROM outbox WHERE entityId = ? ORDER BY seq", arrayOf(id)).use { c ->
                    while (c.moveToNext()) decode(Op.serializer(), c.getString(0))?.let { ops += it }
                }
                val line = (OpApplier.materialize(base, ops, null) as? EntityData.ExpenseLine)?.value?.toRow(id) ?: continue
                db.insert(
                    "expense_lines", SQLiteDatabase.CONFLICT_REPLACE,
                    ContentValues().apply {
                        put("id", line.id)
                        put("expenseId", line.expenseId)
                        put("name", line.name)
                        put("amountMinor", line.amountMinor)
                        put("splitAmong", line.splitAmong)
                        put("position", line.position)
                    },
                )
            }
        }

        private fun <T> decode(serializer: KSerializer<T>, text: String): T? =
            runCatching { TaskyJson.decodeFromString(serializer, text) }.getOrNull()
    }

    abstract fun entities(): EntityDao
    abstract fun outbox(): OutboxDao
    abstract fun queries(): QueryDao

    companion object {
        fun open(context: Context): TaskyDatabase =
            Room.databaseBuilder(context, TaskyDatabase::class.java, "tasky.db")
                // Everything here can be pulled from the server again, except the outbox.
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
