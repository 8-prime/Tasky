package dev.tasky.android.domain

import dev.tasky.android.data.db.EXPENSE_REGULAR
import dev.tasky.android.data.db.EXPENSE_SETTLEMENT
import dev.tasky.android.data.db.ExpenseLineRow
import dev.tasky.android.data.db.ExpenseRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ExpensesTest {
    private var n = 0
    private fun e(paidBy: String, amount: Long, split: List<String>, currency: String = "EUR", settlement: Boolean = false) =
        ExpenseRow(
            "e${n++}", "x", amount, currency, "2026-11-07", paidBy, split.joinToString(","), null, null,
            if (settlement) EXPENSE_SETTLEMENT else EXPENSE_REGULAR,
        )

    @Test
    fun sharesAddUpAndLeftoverCentsGoByAscendingId() {
        assertEquals(mapOf("a" to 334L, "b" to 333L, "c" to 333L), Expenses.shares(1000, listOf("c", "a", "b")))
        assertEquals(mapOf("a" to 500L, "b" to 500L), Expenses.shares(1000, listOf("b", "a")))
        assertEquals(mapOf("a" to 1L, "b" to 1L, "c" to 0L), Expenses.shares(2, listOf("a", "b", "c")))
        assertEquals(mapOf("a" to 7L), Expenses.shares(7, listOf("a", "a")))
        assertTrue(Expenses.shares(5, emptyList()).isEmpty())
    }

    @Test
    fun balancesNetPaymentsAgainstSharesPerCurrency() {
        val b = Expenses.balances(
            listOf(
                e("a", 9000, listOf("a", "b", "c")), // rent: a paid, everyone owes 30
                e("b", 1000, listOf("a", "b")), // b paid 10 for a and b
                e("c", 500, listOf("b"), currency = "USD"),
            ),
        )
        assertEquals(mapOf("a" to 5500L, "b" to -2500L, "c" to -3000L), b["EUR"])
        assertEquals(mapOf("c" to 500L, "b" to -500L), b["USD"])
        b.values.forEach { assertEquals("balances sum to zero", 0L, it.values.sum()) }
    }

    @Test
    fun settlementsMoveBalancesBack() {
        val expenses = listOf(e("a", 4000, listOf("a", "b")), e("b", 2000, listOf("a"), settlement = true))
        assertEquals(mapOf("a" to 0L, "b" to 0L), Expenses.balances(expenses)["EUR"])
        assertEquals(mapOf("EUR" to 4000L), Expenses.spent(expenses))
        assertEquals(mapOf("EUR" to 2000L), Expenses.shareOf("b", expenses))
    }

    @Test
    fun settleUpPaysLargestCreditorFirstAndClearsEverything() {
        val balances = mapOf("a" to 5500L, "b" to -2500L, "c" to -3000L, "d" to 0L)
        val t = Expenses.settleUp(balances, "EUR")
        assertEquals(listOf(Transfer("c", "a", 3000, "EUR"), Transfer("b", "a", 2500, "EUR")), t)

        val chain = mapOf("a" to 700L, "b" to 300L, "c" to -600L, "d" to -400L)
        val result = HashMap(chain)
        for (x in Expenses.settleUp(chain, "EUR")) {
            result.merge(x.from, x.amountMinor, Long::plus)
            result.merge(x.to, -x.amountMinor, Long::plus)
        }
        assertTrue(result.values.all { it == 0L })
        assertTrue(Expenses.settleUp(mapOf("a" to 0L), "EUR").isEmpty())
    }

    @Test
    fun parsesTypedAmounts() {
        assertEquals(1250L, Money.parse("12,50", "EUR"))
        assertEquals(1250L, Money.parse("12.5", "EUR"))
        assertEquals(700L, Money.parse(" 7 ", "EUR"))
        assertEquals(50L, Money.parse(",5", "EUR"))
        assertEquals(1200L, Money.parse("12.00", "EUR"))
        assertEquals(1500L, Money.parse("1500", "JPY"))
        assertNull(Money.parse("1500.5", "JPY"))
        assertNull(Money.parse("1.234,56", "EUR"))
        assertNull(Money.parse("12.345", "EUR"))
        assertNull(Money.parse("0", "EUR"))
        assertNull(Money.parse("-3", "EUR"))
        assertNull(Money.parse("abc", "EUR"))
        assertNull(Money.parse(".", "EUR"))
        assertNull(Money.parse("", "EUR"))
    }

    @Test
    fun formatsInTheDevicesLocale() {
        assertEquals("€12.50", Money.format(1250, "EUR", Locale.US))
        assertEquals("12,50 €", Money.format(1250, "EUR", Locale.GERMANY).replace(' ', ' '))
        assertEquals("¥1,500", Money.format(1500, "JPY", Locale.US).replace('￥', '¥'))
        assertEquals("12.50 XYZ", Money.format(1250, "XYZ", Locale.US))
        assertEquals("12,50", Money.toInput(1250, "EUR", Locale.GERMANY))
        assertEquals("12.50", Money.toInput(1250, "EUR", Locale.US))
        assertEquals("€12.00 + \$5.00", Money.formatAll(mapOf("USD" to 500L, "EUR" to 1200L), Locale.US))
        assertEquals("EUR", Money.localCurrency(Locale.GERMANY))
    }

    private fun line(id: String, expenseId: String, amount: Long, split: List<String>, position: Int = 0, name: String = "x") =
        ExpenseLineRow(id, expenseId, name, amount, split.joinToString(","), position)

    @Test
    fun negativeAmountsAreRoundedDownThenLeftoverCentsGoByAscendingId() {
        assertEquals(mapOf("a" to -2L, "b" to -2L, "c" to -3L), Expenses.shares(-7, listOf("c", "a", "b")))
        assertEquals(-7L, Expenses.shares(-7, listOf("c", "a", "b")).values.sum())
    }

    @Test
    fun roundsExactlyEvenWhenTheCommonDenominatorOverflowsALong() {
        val ids = (0 until 100).map { "m" + it.toString().padStart(3, '0') }
        // Sizes 89..100: their lcm is far beyond Long.MAX_VALUE.
        val lines = (0 until 12).map { i -> line("l$i", "x", 999_999_999_999L - i, ids.take(89 + i)) }
        val amount = 12_000_000_000_001L
        val got = Expenses.expenseShares(amount, ids, lines)
        assertEquals(100, got.size)
        assertEquals(amount, got.values.sum())
        // m000..m088 are in every group, so their exact shares are equal and their shares differ by at most a cent.
        val head = ids.take(89).map { got.getValue(it) }
        assertEquals(1L, head.max() - head.min())
    }

    @Test
    fun settlementsIgnoreLines() {
        val s = e("a", 2000, listOf("b"), settlement = true)
        val lines = listOf(line("l1", s.id, 500, listOf("a")))
        assertEquals(mapOf("b" to 2000L), Expenses.expenseShares(s, lines))
        assertEquals(mapOf("a" to 2000L, "b" to -2000L), Expenses.balances(listOf(s)) { lines }["EUR"])
    }

    @Test
    fun myShareCountsLines() {
        val shop = e("a", 4250, listOf("a", "b"))
        val lines = listOf(line("l1", shop.id, 399, listOf("b")))
        assertEquals(mapOf("EUR" to 2324L), Expenses.shareOf("b", listOf(shop)) { if (it == shop.id) lines else emptyList() })
        assertEquals(mapOf("EUR" to 2125L), Expenses.shareOf("b", listOf(shop)))
    }

    @Test
    fun parsesSignedLineAmounts() {
        assertEquals(-325L, Money.parseSigned("-3,25", "EUR"))
        assertEquals(-325L, Money.parseSigned("− 3.25", "EUR"))
        assertEquals(325L, Money.parseSigned("+3.25", "EUR"))
        assertEquals(399L, Money.parseSigned("3,99", "EUR"))
        assertNull(Money.parseSigned("0", "EUR"))
        assertNull(Money.parseSigned("-0,00", "EUR"))
        assertNull(Money.parseSigned("--3", "EUR"))
        assertNull(Money.parseSigned("-", "EUR"))
        assertNull(Money.parseSigned("10000000000.01", "EUR"))
        assertEquals(-1_000_000_000_000L, Money.parseSigned("-10000000000", "EUR"))
        assertEquals("-3,25", Money.toInput(-325, "EUR", Locale.GERMANY))
    }

    @Test
    fun parsesLineDrafts() {
        val ok = ExpenseLines.parse(LineDraft("k", null, " Shampoo ", "3,99", listOf("b", "b")), "EUR")
        assertEquals(LineInput(null, "Shampoo", 399, listOf("b")), ok)
        assertNull(ExpenseLines.parse(LineDraft("k", null, " ", "3,99", listOf("b")), "EUR"))
        assertNull(ExpenseLines.parse(LineDraft("k", null, "Shampoo", "", listOf("b")), "EUR"))
        assertNull(ExpenseLines.parse(LineDraft("k", null, "Shampoo", "3,99", emptyList()), "EUR"))
        assertNull(ExpenseLines.parse(LineDraft("k", null, "x".repeat(201), "3,99", listOf("b")), "EUR"))
        assertTrue(LineDraft("k", null, " ", "", listOf("b")).isBlank)
    }

    @Test
    fun lineChangesSendOnlyWhatChangedAndKeepPositionsWherePossible() {
        val base = listOf(
            line("l1", "x", 100, listOf("a"), position = 0, name = "Milk"),
            line("l2", "x", 200, listOf("a", "b"), position = 1, name = "Bread"),
            line("l3", "x", 300, listOf("b"), position = 2, name = "Soap"),
        )
        fun input(l: ExpenseLineRow) = LineInput(l.id, l.name, l.amountMinor, l.participants)

        // Unchanged (members in another order are the same).
        val same = ExpenseLines.changes(base, base.map { input(it).copy(splitAmong = it.participants.reversed()) })
        assertEquals(LineChanges(emptyList(), emptyList(), emptyList()), same)

        // Appending a line, editing one and removing another.
        val edited = ExpenseLines.changes(
            base,
            listOf(input(base[0]).copy(amountMinor = 150), input(base[2]), LineInput(null, "Eggs", -50, listOf("b"))),
        )
        assertEquals(listOf(LineValues("Eggs", -50, listOf("b"), 3)), edited.added)
        assertEquals(listOf(LineChange("l1", amountMinor = 150)), edited.changed)
        assertEquals(listOf("l2"), edited.removed)

        // Moving the last line to the top rewrites only the positions the order needs.
        val moved = ExpenseLines.changes(base, listOf(input(base[2]), input(base[0]), input(base[1])))
        assertEquals(listOf(LineChange("l1", position = 3), LineChange("l2", position = 4)), moved.changed)

        // A new expense's lines are numbered from 0.
        val fresh = ExpenseLines.changes(emptyList(), listOf(LineInput(null, "A", 1, listOf("a")), LineInput(null, "B", 2, listOf("a"))))
        assertEquals(listOf(0, 1), fresh.added.map { it.position })
    }
}
