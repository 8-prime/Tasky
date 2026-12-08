package dev.tasky.android.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.api.TaskyJson
import dev.tasky.android.data.db.TaskyDatabase
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LocalStore
import dev.tasky.api.ContributionField
import dev.tasky.api.Op
import dev.tasky.api.OpAction
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Editing the amount, unit and note of an item already on a grocery list. */
@RunWith(RobolectricTestRunner::class)
class ContributionEditTest {
    private lateinit var db: TaskyDatabase
    private lateinit var repo: TaskyRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TaskyDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = TaskyRepository(LocalStore(db) { "a" }, Hlc("t")) {}
    }

    @After
    fun tearDown() = db.close()

    private suspend fun outbox(): List<Op> = db.outbox().all().map { TaskyJson.decodeFromString(Op.serializer(), it.op) }

    @Test
    fun addsAnAmountToAnItemAddedWithoutOne() = runBlocking {
        val listId = repo.createList("Groceries")
        val itemId = repo.addToList(listId, "Milk", null, null)
        val c = db.queries().lineContributions(listId, itemId).single()
        val before = outbox().size

        repo.updateContribution(c, 2.0, " l ", "  ")

        val edited = db.queries().lineContributions(listId, itemId).single()
        assertEquals(2.0, edited.amount)
        assertEquals("l", edited.unit)
        assertNull(edited.note)
        // Only the changed fields are sent: the blank note was already empty.
        assertEquals(
            listOf(ContributionField.Amount(2.0), ContributionField.Unit("l")),
            outbox().drop(before).map { (it.action as OpAction.SetContribution).value },
        )
    }

    @Test
    fun clearsAnAmountAndChangesTheNote() = runBlocking {
        val listId = repo.createList("Groceries")
        val itemId = repo.addToList(listId, "Flour", 500.0, "g", "fine")
        val c = db.queries().lineContributions(listId, itemId).single()

        repo.updateContribution(c, null, null, "whole wheat")

        val edited = db.queries().lineContributions(listId, itemId).single()
        assertNull(edited.amount)
        assertNull(edited.unit)
        assertEquals("whole wheat", edited.note)
    }

    @Test
    fun nothingChangedSendsNothing() = runBlocking {
        val listId = repo.createList("Groceries")
        val itemId = repo.addToList(listId, "Eggs", 6.0, null)
        val c = db.queries().lineContributions(listId, itemId).single()
        val before = outbox().size

        repo.updateContribution(c, 6.0, "", null)

        assertEquals(before, outbox().size)
    }
}
