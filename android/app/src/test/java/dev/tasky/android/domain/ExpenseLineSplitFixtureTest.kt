package dev.tasky.android.domain

import dev.tasky.android.api.TaskyJson
import dev.tasky.android.data.db.EXPENSE_REGULAR
import dev.tasky.android.data.db.ExpenseLineRow
import dev.tasky.android.data.db.ExpenseRow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Runs docs/fixtures/expense-line-split.json, the split rules shared with the web client (see
 * docs/fixtures/README.md). A failure here means the platforms would show different balances.
 */
class ExpenseLineSplitFixtureTest {
    private fun fixture(): JsonObject {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val f = File(dir, "docs/fixtures/expense-line-split.json")
            if (f.isFile) return TaskyJson.parseToJsonElement(f.readText()).jsonObject
            dir = dir.parentFile
        }
        error("docs/fixtures/expense-line-split.json not found above ${System.getProperty("user.dir")}")
    }

    private fun JsonElement.strings(): List<String> = jsonArray.map { it.jsonPrimitive.content }
    private fun JsonElement.amounts(): Map<String, Long> = jsonObject.mapValues { it.value.jsonPrimitive.long }

    private class Case(val name: String, val expense: ExpenseRow, val lines: List<ExpenseLineRow>, val json: JsonObject)

    private fun cases(): List<Case> = fixture().getValue("cases").jsonArray.mapIndexed { i, c ->
        val o = c.jsonObject
        val e = o.getValue("expense").jsonObject
        val expense = ExpenseRow(
            id = "expense-$i", description = o.getValue("name").jsonPrimitive.content,
            amountMinor = e.getValue("amount_minor").jsonPrimitive.long, currency = "EUR", date = "2026-12-01",
            paidBy = e.getValue("paid_by").jsonPrimitive.content, splitAmong = e.getValue("split_among").strings().joinToString(","),
            category = null, note = null, kind = EXPENSE_REGULAR,
        )
        val lines = o.getValue("lines").jsonArray.mapIndexed { n, l ->
            val line = l.jsonObject
            ExpenseLineRow(
                id = "line-$i-$n", expenseId = expense.id, name = line.getValue("name").jsonPrimitive.content,
                amountMinor = line.getValue("amount_minor").jsonPrimitive.long,
                splitAmong = line.getValue("split_among").strings().joinToString(","), position = n,
            )
        }
        Case(expense.description, expense, lines, o)
    }

    @Test
    fun fixtureHasCases() {
        assertTrue(cases().size >= 5)
    }

    @Test
    fun remainders() {
        for (c in cases()) {
            assertEquals(c.name, c.json.getValue("expected_remainder").jsonPrimitive.long, Expenses.remainder(c.expense.amountMinor, c.lines))
        }
    }

    @Test
    fun sharesInAscendingIdOrder() {
        for (c in cases()) {
            val expected = c.json.getValue("expected_shares").amounts()
            val actual = Expenses.expenseShares(c.expense, c.lines)
            assertEquals(c.name, expected, actual)
            assertEquals(c.name, expected.keys.toList(), actual.keys.toList())
            assertEquals(c.name, c.expense.amountMinor, actual.values.sum())
        }
    }

    @Test
    fun balances() {
        for (c in cases()) {
            val expected = c.json.getValue("expected_balances").amounts()
            val actual = Expenses.balances(listOf(c.expense)) { id -> if (id == c.expense.id) c.lines else emptyList() }
            assertEquals(c.name, expected, actual.getValue("EUR"))
            assertEquals(c.name, 0L, actual.getValue("EUR").values.sum())
        }
    }

    @Test
    fun lineOrderDoesNotMatter() {
        for (c in cases()) {
            assertEquals(c.name, Expenses.expenseShares(c.expense, c.lines), Expenses.expenseShares(c.expense, c.lines.reversed()))
        }
    }
}
