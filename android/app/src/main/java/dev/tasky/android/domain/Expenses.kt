package dev.tasky.android.domain

import dev.tasky.android.data.db.ExpenseLineRow
import dev.tasky.android.data.db.ExpenseRow
import java.math.BigDecimal
import java.math.BigInteger
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/** Amounts are whole minor units (cents) of an ISO 4217 currency, never floating point. */
object Money {
    const val FALLBACK_CURRENCY = "EUR"

    fun isValidCode(code: String) = code.length == 3 && code.all { it in 'A'..'Z' }

    fun fractionDigits(currency: String): Int =
        runCatching { Currency.getInstance(currency).defaultFractionDigits }.getOrNull()?.takeIf { it >= 0 } ?: 2

    /** The currency of the device's region, used until the household has expenses. */
    fun localCurrency(locale: Locale = Locale.getDefault()): String =
        runCatching { Currency.getInstance(locale).currencyCode }.getOrNull()?.takeIf(::isValidCode) ?: FALLBACK_CURRENCY

    /**
     * Parses what someone typed ("12,50", "12.5", "7") into minor units. Either `.` or `,` is the
     * decimal separator; grouping separators aren't accepted. Returns null for anything that isn't
     * a positive amount with at most the currency's number of decimals.
     */
    fun parse(input: String, currency: String): Long? {
        val s = input.filterNot { it == ' ' || it == ' ' || it == ' ' }
        if (s.isEmpty() || s.count { it == '.' || it == ',' } > 1) return null
        val normalized = s.replace(',', '.')
        if (!normalized.all { it.isDigit() || it == '.' } || normalized.none { it.isDigit() }) return null
        val value = normalized.toBigDecimalOrNull() ?: return null
        val digits = fractionDigits(currency)
        if (value.stripTrailingZeros().scale() > digits) return null
        return runCatching { value.movePointRight(digits).longValueExact() }.getOrNull()?.takeIf { it > 0 }
    }

    /** The largest amount the server accepts, in minor units (either way for expense lines). */
    const val MAX_AMOUNT_MINOR = 1_000_000_000_000L

    /**
     * Like [parse], for amounts that may be negative (an expense line for a return or a
     * discount): a leading `-` or `−` negates. Returns null for zero and for anything beyond
     * [MAX_AMOUNT_MINOR] either way.
     */
    fun parseSigned(input: String, currency: String): Long? {
        val s = input.filterNot { it.isWhitespace() || it == '\u00a0' || it == '\u202f' }
        val negative = s.startsWith('-') || s.startsWith('−')
        val unsigned = if (negative || s.startsWith('+')) s.drop(1) else s
        if (unsigned.startsWith('-') || unsigned.startsWith('−') || unsigned.startsWith('+')) return null
        val minor = parse(unsigned, currency)?.takeIf { it <= MAX_AMOUNT_MINOR } ?: return null
        return if (negative) -minor else minor
    }

    /** Minor units as editable text, e.g. `12,50` in a German locale (`-3,25` when negative). */
    fun toInput(minor: Long, currency: String, locale: Locale = Locale.getDefault()): String {
        val text = BigDecimal.valueOf(minor, fractionDigits(currency)).toPlainString()
        return text.replace('.', DecimalFormatSymbols.getInstance(locale).decimalSeparator)
    }

    fun format(minor: Long, currency: String, locale: Locale = Locale.getDefault()): String {
        val digits = fractionDigits(currency)
        val value = BigDecimal.valueOf(minor, digits)
        val known = runCatching { Currency.getInstance(currency) }.getOrNull()
            ?: return NumberFormat.getNumberInstance(locale).apply {
                minimumFractionDigits = digits
                maximumFractionDigits = digits
            }.format(value) + " " + currency
        return NumberFormat.getCurrencyInstance(locale).apply {
            this.currency = known
            minimumFractionDigits = digits
            maximumFractionDigits = digits
        }.format(value)
    }

    /** Several currencies side by side: `€12.00 + $5.00`. */
    fun formatAll(byCurrency: Map<String, Long>, locale: Locale = Locale.getDefault()): String =
        byCurrency.entries.sortedBy { it.key }.joinToString(" + ") { format(it.value, it.key, locale) }
}

/** A suggested repayment: [from] pays [to] to settle up. */
data class Transfer(val from: String, val to: String, val amountMinor: Long, val currency: String)

/** What the share rules need of an expense line: its amount and the people sharing it. */
interface LineAmount {
    val amountMinor: Long
    val participants: List<String>
}

/** The live lines of an expense (none for settlements or unknown ids). */
typealias LinesOf = (expenseId: String) -> List<LineAmount>

/**
 * Expense book arithmetic (docs/API.md "Expenses", docs/fixtures/expense-line-split.json). Every
 * device computes balances from the same entries with the same integer rules, so they agree to
 * the cent.
 */
object Expenses {
    private val noLines: LinesOf = { emptyList() }

    /** [amountMinor] split equally between [participants] by the same rule: the expense without lines. */
    fun shares(amountMinor: Long, participants: List<String>): Map<String, Long> =
        expenseShares(amountMinor, participants, emptyList())

    /** What the lines don't cover: the amount minus their sum. Zero or negative is fine. */
    fun remainder(amountMinor: Long, lines: List<LineAmount>): Long = amountMinor - lines.sumOf { it.amountMinor }

    /**
     * Each member's share of one expense (docs/API.md "Expenses"): every line is shared by its own
     * members and the [remainder] by [splitAmong]; each member's exact share is rounded once for
     * the whole expense, the leftover cents going to the largest fractions (ties by ascending id).
     * The shares add up to the amount and each is within a cent of exact. Everyone named in the
     * expense or a line is included, even with 0, in ascending id order. Without lines this is the
     * plain equal split.
     */
    fun expenseShares(amountMinor: Long, splitAmong: List<String>, lines: List<LineAmount>): Map<String, Long> {
        val groups = lines.map { it.amountMinor to it.participants.distinct() }.toMutableList()
        val rest = remainder(amountMinor, lines)
        if (rest != 0L) groups += rest to splitAmong.distinct()
        val shared = groups.filter { it.second.isNotEmpty() }
        val members = (splitAmong + lines.flatMap { it.participants }).toSortedSet()
        // Exact shares as n / d with a common denominator. d can be huge (the lcm of up to 100
        // group sizes), hence BigInteger.
        var d = BigInteger.ONE
        for ((_, people) in shared) {
            val size = people.size.toBigInteger()
            d = d / d.gcd(size) * size
        }
        val n = members.associateWithTo(HashMap()) { BigInteger.ZERO }
        for ((amount, people) in shared) {
            val part = amount.toBigInteger() * (d / people.size.toBigInteger())
            for (m in people) n[m] = n.getValue(m) + part
        }
        // Floor towards minus infinity; the fraction (n - floor * d) is in [0, d).
        val floor = n.mapValues { (_, v) -> v.divideAndRemainder(d).let { (q, r) -> if (r.signum() < 0) q - BigInteger.ONE else q } }
        val fraction = n.mapValues { (m, v) -> v - floor.getValue(m) * d }
        // Cents left after rounding everyone down: one more each for the largest fractions.
        val total = shared.fold(BigInteger.ZERO) { sum, (amount) -> sum + amount.toBigInteger() }
        val k = floor.values.fold(total) { left, f -> left - f }.toInt()
        val up = members.sortedWith(compareByDescending<String> { fraction.getValue(it) }.thenBy { it }).take(k).toSet()
        return members.associateWithTo(java.util.TreeMap()) { floor.getValue(it).longValueExact() + if (it in up) 1 else 0 }
    }

    /** [expenseShares] of a stored entry. Settlements have no lines, so any are ignored. */
    fun expenseShares(e: ExpenseRow, lines: List<LineAmount> = emptyList()): Map<String, Long> =
        expenseShares(e.amountMinor, e.participants, if (e.isSettlement) emptyList() else lines)

    /**
     * Net balance per currency and member: what they paid minus their shares. Positive means the
     * household owes them money; negative means they owe. Settlements count the same way, which
     * is what moves a balance back towards zero.
     */
    fun balances(expenses: List<ExpenseRow>, linesOf: LinesOf = noLines): Map<String, Map<String, Long>> {
        val out = HashMap<String, HashMap<String, Long>>()
        for (e in expenses) {
            val book = out.getOrPut(e.currency) { HashMap() }
            book.merge(e.paidBy, e.amountMinor, Long::plus)
            for ((user, share) in expenseShares(e, linesOf(e.id))) book.merge(user, -share, Long::plus)
        }
        return out
    }

    /**
     * A short list of payments that brings every balance in [balances] to zero: the largest debtor
     * repeatedly pays the largest creditor. Ties are broken by id so every device suggests the same.
     */
    fun settleUp(balances: Map<String, Long>, currency: String): List<Transfer> {
        val creditors = balances.filter { it.value > 0 }.map { it.key to it.value }.toMutableList()
        val debtors = balances.filter { it.value < 0 }.map { it.key to -it.value }.toMutableList()
        val order = compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first }
        val transfers = ArrayList<Transfer>()
        while (creditors.isNotEmpty() && debtors.isNotEmpty()) {
            creditors.sortWith(order)
            debtors.sortWith(order)
            val (to, owed) = creditors[0]
            val (from, owes) = debtors[0]
            val amount = minOf(owed, owes)
            transfers += Transfer(from, to, amount, currency)
            if (owed == amount) creditors.removeAt(0) else creditors[0] = to to owed - amount
            if (owes == amount) debtors.removeAt(0) else debtors[0] = from to owes - amount
        }
        return transfers
    }

    /** What was spent, per currency. Settlements only move money around, so they don't count. */
    fun spent(expenses: List<ExpenseRow>): Map<String, Long> =
        expenses.filter { !it.isSettlement }.groupBy { it.currency }.mapValues { (_, es) -> es.sumOf { it.amountMinor } }

    /** [user]'s part of what was spent, per currency (zero entries left out). */
    fun shareOf(user: String, expenses: List<ExpenseRow>, linesOf: LinesOf = noLines): Map<String, Long> =
        expenses.filter { !it.isSettlement }
            .groupBy { it.currency }
            .mapValues { (_, es) -> es.sumOf { expenseShares(it, linesOf(it.id))[user] ?: 0L } }
            .filterValues { it != 0L }
}

// ---------- itemizing ----------

/** One line of the expense editor, as typed. [id] is set for lines that already exist. */
data class LineDraft(val key: String, val id: String?, val name: String, val amount: String, val split: List<String>) {
    /** A line the editor ignores: nothing typed yet. */
    val isBlank: Boolean get() = name.isBlank() && amount.isBlank()
}

/** A line ready to save, in display order. */
data class LineInput(
    val id: String?,
    val name: String,
    override val amountMinor: Long,
    val splitAmong: List<String>,
) : LineAmount {
    override val participants: List<String> get() = splitAmong
}

/** A line's values as stored. */
data class LineValues(val name: String, val amountMinor: Long, val splitAmong: List<String>, val position: Int)

/** Changes to one existing line: only the fields that differ are set. */
data class LineChange(
    val id: String,
    val name: String? = null,
    val amountMinor: Long? = null,
    val splitAmong: List<String>? = null,
    val position: Int? = null,
)

data class LineChanges(val added: List<LineValues>, val changed: List<LineChange>, val removed: List<String>)

object ExpenseLines {
    const val MAX_NAME = 200
    const val MAX_MEMBERS = 100

    fun draft(key: String, line: ExpenseLineRow, currency: String): LineDraft =
        LineDraft(key, line.id, line.name, Money.toInput(line.amountMinor, currency), line.participants)

    /** [d] as a line to save, or null if it isn't valid (see docs/API.md for the limits). */
    fun parse(d: LineDraft, currency: String): LineInput? {
        val name = d.name.trim()
        val amount = Money.parseSigned(d.amount, currency)
        val split = d.split.distinct()
        if (name.isEmpty() || name.length > MAX_NAME || amount == null || split.isEmpty() || split.size > MAX_MEMBERS) return null
        return LineInput(d.id, name, amount, split)
    }

    private fun sameMembers(a: List<String>, b: List<String>) = a.size == b.size && a.toSet() == b.toSet()

    /**
     * Line creates, per-field updates and deletes turning [base] (the lines as the editor opened)
     * into [lines] (in display order). Positions only change where the order requires it: a line
     * keeps its position while that is above the previous line's, otherwise it goes right after
     * it, so appending or moving one line rewrites as few positions as possible.
     */
    fun changes(base: List<ExpenseLineRow>, lines: List<LineInput>): LineChanges {
        val before = base.associateBy { it.id }
        val added = ArrayList<LineValues>()
        val changed = ArrayList<LineChange>()
        val kept = HashSet<String>()
        var previous: Int? = null
        for (l in lines) {
            val old = l.id?.let { before[it] }
            val position = when {
                old != null && (previous == null || old.position > previous) -> old.position
                previous == null -> 0
                else -> previous + 1
            }
            previous = position
            if (old == null) {
                added += LineValues(l.name, l.amountMinor, l.splitAmong, position)
                continue
            }
            kept += old.id
            val c = LineChange(
                id = old.id,
                name = l.name.takeIf { it != old.name },
                amountMinor = l.amountMinor.takeIf { it != old.amountMinor },
                splitAmong = l.splitAmong.takeIf { !sameMembers(it, old.participants) },
                position = position.takeIf { it != old.position },
            )
            if (c != LineChange(old.id)) changed += c
        }
        return LineChanges(added, changed, base.filter { it.id !in kept }.map { it.id })
    }
}
