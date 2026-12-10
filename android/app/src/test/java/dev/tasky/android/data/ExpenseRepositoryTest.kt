package dev.tasky.android.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.api.TaskyJson
import dev.tasky.android.data.db.TaskyDatabase
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LocalStore
import dev.tasky.android.domain.Expenses
import dev.tasky.android.domain.LineInput
import dev.tasky.api.Entity
import dev.tasky.api.EntityData
import dev.tasky.api.EntityKind
import dev.tasky.api.ExpenseField
import dev.tasky.api.ExpenseLineData
import dev.tasky.api.ExpenseLineField
import dev.tasky.api.ExpenseKind
import dev.tasky.api.Op
import dev.tasky.api.OpAction
import dev.tasky.api.SyncResponse
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ExpenseRepositoryTest {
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

    private suspend fun outbox(): List<OpAction> =
        db.outbox().all().map { TaskyJson.decodeFromString(Op.serializer(), it.op).action }

    private fun input(amount: Long = 4_250, split: List<String> = listOf("a", "b")) =
        TaskyRepository.ExpenseInput(" Weekly shop ", amount, "EUR", "2026-11-07", "a", split, category = " ", note = null)

    @Test
    fun createStoresTheEntryAndQueuesOneOp() = runBlocking {
        val id = repo.createExpense(input())
        val row = db.queries().expenses().first().single()
        assertEquals(id, row.id)
        assertEquals("Weekly shop", row.description)
        assertEquals(listOf("a", "b"), row.participants)
        assertNull("blank category is stored as null", row.category)
        assertEquals("expense", row.kind)
        assertEquals(1, outbox().size)
    }

    @Test
    fun updateSendsOnlyChangedFields() = runBlocking {
        repo.createExpense(input())
        val row = db.queries().expenses().first().single()
        // Same people in another order is no change.
        repo.updateExpense(row, input(amount = 4_390, split = listOf("b", "a")))
        val sets = outbox().drop(1)
        assertEquals(listOf<OpAction>(OpAction.SetExpense(ExpenseField.AmountMinor(4_390))), sets)
        assertEquals(4_390L, db.queries().expenses().first().single().amountMinor)
    }

    @Test
    fun reversingASettlementReplacesIt() = runBlocking {
        val first = repo.recordSettlement(from = "b", to = "a", amountMinor = 2_000, currency = "EUR", date = "2026-11-07")
        val row = db.queries().expenses().first().single()
        repo.updateExpense(row, TaskyRepository.ExpenseInput(row.description, 2_000, "EUR", row.date, "a", listOf("b")))
        val now = db.queries().expenses().first().single()
        assertTrue(now.id != first)
        assertEquals("a" to listOf("b"), now.paidBy to now.participants)
        assertEquals(ExpenseKind.Settlement.string, now.kind)
        assertTrue(outbox().any { it is OpAction.Delete })
    }

    private fun line(name: String, amount: Long, split: List<String>, id: String? = null) = LineInput(id, name, amount, split)

    @Test
    fun createWithLinesQueuesTheExpenseThenItsLines() = runBlocking {
        val id = repo.createExpense(input().copy(lines = listOf(line("Shampoo", 399, listOf("b")), line("Deposit", -25, listOf("a", "b")))))
        val actions = outbox()
        assertTrue(actions[0] is OpAction.Create)
        assertEquals(3, actions.size)
        val lines = repo.linesOf(id)
        assertEquals(listOf("Shampoo" to 0, "Deposit" to 1), lines.map { it.name to it.position })
        assertEquals(listOf(399L, -25L), lines.map { it.amountMinor })
        assertTrue(lines.all { it.expenseId == id })
        // Shampoo for b; the deposit and the remainder 3876 between a and b: a 1925.5, b 2324.5, a's half cent rounds up.
        val shares = Expenses.expenseShares(db.queries().expenses().first().single(), db.queries().expenseLines().first())
        assertEquals(mapOf("a" to 1926L, "b" to 2324L), shares)
    }

    @Test
    fun updateSendsOnlyTheLineChanges() = runBlocking {
        val id = repo.createExpense(input().copy(lines = listOf(line("Shampoo", 399, listOf("b")), line("Soap", 150, listOf("a")))))
        val row = db.queries().expenses().first().single()
        val base = repo.linesOf(id)
        val sent = outbox().size
        repo.updateExpense(
            row,
            input().copy(lines = listOf(line("Shampoo", 399, listOf("a", "b"), id = base[0].id), line("Wine", 700, listOf("a")))),
            base,
        )
        val actions = outbox().drop(sent)
        assertEquals(OpAction.SetExpenseLine(ExpenseLineField.SplitAmong(listOf("a", "b"))), actions[0])
        assertEquals(OpAction.Delete(EntityKind.ExpenseLine), actions[1])
        assertTrue(actions[2] is OpAction.Create)
        assertEquals(3, actions.size)
        assertEquals(listOf("Shampoo", "Wine"), repo.linesOf(id).map { it.name })

        // Lines left as they are when the input doesn't mention them; removing all of them is an equal split again.
        repo.updateExpense(row, input(), repo.linesOf(id))
        assertEquals(2, repo.linesOf(id).size)
        repo.updateExpense(row, input().copy(lines = emptyList()), repo.linesOf(id))
        assertTrue(repo.linesOf(id).isEmpty())
        assertTrue(db.queries().expenseLines().first().isEmpty())
    }

    @Test
    fun settlementsCantBeItemized() = runBlocking {
        val id = repo.createExpense(input().copy(lines = listOf(line("Shampoo", 399, listOf("b")))), ExpenseKind.Settlement)
        assertTrue(repo.linesOf(id).isEmpty())
        assertEquals(1, outbox().size)
    }

    @Test
    fun deletingAnExpenseDeletesItsLinesAndUndoBringsBackTheExpenseFirst() = runBlocking {
        val id = repo.createExpense(input().copy(lines = listOf(line("Shampoo", 399, listOf("b")), line("Soap", 150, listOf("a")))))
        val lines = repo.linesOf(id)
        val sent = outbox().size

        val undo = repo.deleteExpense(id)!!
        val deletes = db.outbox().all().drop(sent).map { it.entityId }
        assertEquals(lines.map { it.id } + id, deletes)
        assertTrue(db.queries().expenses().first().isEmpty())
        assertTrue(db.queries().expenseLines().first().isEmpty())

        val undone = db.outbox().all().size
        repo.undo(undo)
        val creates = db.outbox().all().drop(undone).map { it.entityId }
        assertEquals(id, creates.first())
        assertEquals(lines.map { it.id }.toSet(), creates.drop(1).toSet())
        assertEquals(lines, repo.linesOf(id))
    }

    @Test
    fun linesOfADeletedExpenseAreIgnored() = runBlocking {
        val id = repo.createExpense(input())
        // A line added on a device that was offline while the expense was deleted.
        val store = LocalStore(db) { "a" }
        repo.deleteExpense(id)
        store.applySyncResponse(
            emptyList(),
            SyncResponse(
                listOf(Entity("l1", 1, false, EntityData.ExpenseLine(ExpenseLineData(id, "Late", 100, listOf("a"), 0)), null, 0)),
                emptyList(), emptyList(), 1, false, false, 0,
            ),
        )
        assertEquals("Late", db.entities().expenseLine("l1")?.name)
        assertTrue(db.queries().expenseLines().first().isEmpty())
        assertTrue(repo.linesOf(id).isEmpty())
    }

    @Test
    fun linesFromTheServerAreShown() = runBlocking {
        val id = repo.createExpense(input())
        LocalStore(db) { "a" }.applySyncResponse(
            emptyList(),
            SyncResponse(
                listOf(Entity("l1", 1, false, EntityData.ExpenseLine(ExpenseLineData(id, "Shampoo", 399, listOf("b"), 0)), null, 0)),
                emptyList(), emptyList(), 1, false, false, 0,
            ),
        )
        assertEquals(listOf("Shampoo"), repo.linesOf(id).map { it.name })
    }
}
