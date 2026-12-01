package dev.tasky.android.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import dev.tasky.android.data.db.TaskyDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Upgrading the app must keep local data, above all the outbox of unsent edits. */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TaskyDatabase::class.java)

    @Test
    fun v1ToV2AddsListKindsAndKeepsTheOutbox() {
        helper.createDatabase(DB, 1).apply {
            execSQL("INSERT INTO lists (id, name) VALUES ('l1', 'Groceries')")
            execSQL("INSERT INTO outbox (entityId, op, inFlight) VALUES ('e1', '{\"pending\":true}', 0)")
            close()
        }

        val db = helper.runMigrationsAndValidate(DB, 2, true)

        db.query("SELECT kind, body FROM lists WHERE id = 'l1'").use { c ->
            c.moveToFirst()
            assertEquals("grocery", c.getString(0))
            assertNull(c.getString(1))
        }
        db.query("SELECT entityId, op FROM outbox").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals("e1", c.getString(0))
        }
        db.query("SELECT COUNT(*) FROM list_entries").use { c ->
            c.moveToFirst()
            assertEquals(0, c.getInt(0))
        }
        db.close()
    }

    @Test
    fun v2ToV3AddsExpensesAndKeepsTheOutbox() {
        helper.createDatabase(DB, 2).apply {
            execSQL("INSERT INTO lists (id, name, kind) VALUES ('l1', 'Groceries', 'grocery')")
            execSQL("INSERT INTO outbox (entityId, op, inFlight) VALUES ('e1', '{\"pending\":true}', 0)")
            close()
        }

        val db = helper.runMigrationsAndValidate(DB, 3, true)

        db.query("SELECT COUNT(*) FROM lists").use { c ->
            c.moveToFirst()
            assertEquals(1, c.getInt(0))
        }
        db.query("SELECT entityId FROM outbox").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals("e1", c.getString(0))
        }
        db.execSQL(
            "INSERT INTO expenses (id, description, amountMinor, currency, date, paidBy, splitAmong, kind) " +
                "VALUES ('x', 'Rent', 100000, 'EUR', '2026-11-01', 'a', 'a,b', 'expense')",
        )
        db.close()
    }

    @Test
    fun v3ToV4ReplacesFreeTextCategoriesAndKeepsTheOutbox() {
        helper.createDatabase(DB, 3).apply {
            execSQL("INSERT INTO items (id, name, normName, category, defaultUnit) VALUES ('i1', 'Milk', 'milk', 'Dairy', 'l')")
            execSQL("INSERT INTO outbox (entityId, op, inFlight) VALUES ('e1', '{\"pending\":true}', 0)")
            close()
        }

        val db = helper.runMigrationsAndValidate(DB, 4, true)

        // The server turns the old text into a category id; until it arrives the item is automatic.
        db.query("SELECT name, defaultUnit, categoryId FROM items WHERE id = 'i1'").use { c ->
            c.moveToFirst()
            assertEquals("Milk", c.getString(0))
            assertEquals("l", c.getString(1))
            assertNull(c.getString(2))
        }
        db.query("SELECT entityId FROM outbox").use { c ->
            assertEquals(1, c.count)
        }
        db.execSQL("INSERT INTO categories (id, name, `key`) VALUES ('c1', 'Dairy & eggs', 'dairy')")
        db.execSQL("INSERT INTO stores (id, name, categoryOrder) VALUES ('s1', 'Aldi', 'c1')")
        db.close()
    }

    @Test
    fun v4ToV5AddsRecipeFieldsAndKeepsMealsAndTheOutbox() {
        helper.createDatabase(DB, 4).apply {
            execSQL("INSERT INTO meals (id, name, defaultServings, notes, url) VALUES ('m1', 'Pasta', 2, 'Salt the water', NULL)")
            execSQL("INSERT INTO meal_ingredients (id, mealId, itemId, amount, unit, note) VALUES ('i1', 'm1', 'x', 200.0, 'g', NULL)")
            execSQL("INSERT INTO outbox (entityId, op, inFlight) VALUES ('e1', '{\"pending\":true}', 0)")
            close()
        }

        val db = helper.runMigrationsAndValidate(DB, 5, true)

        db.query(
            "SELECT name, notes, steps, prepMinutes, cookMinutes, imageUrl, tags, course, cuisine, diets, difficulty " +
                "FROM meals WHERE id = 'm1'",
        ).use { c ->
            c.moveToFirst()
            assertEquals("Pasta", c.getString(0))
            assertEquals("Salt the water", c.getString(1))
            assertEquals("[]", c.getString(2))
            assertTrue(c.isNull(3) && c.isNull(4) && c.isNull(5))
            assertEquals("[]", c.getString(6))
            assertEquals("[]", c.getString(7))
            assertNull(c.getString(8))
            assertEquals("[]", c.getString(9))
            assertNull(c.getString(10))
        }
        db.query("SELECT amount, section FROM meal_ingredients WHERE id = 'i1'").use { c ->
            c.moveToFirst()
            assertEquals(200.0, c.getDouble(0), 0.0)
            assertNull(c.getString(1))
        }
        db.query("SELECT entityId FROM outbox").use { c ->
            assertEquals(1, c.count)
        }
        db.close()
    }

    private companion object {
        const val DB = "migration-test.db"
    }
}
