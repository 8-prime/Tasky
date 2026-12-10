package dev.tasky.android.domain

import dev.tasky.api.ReceiptDraft
import dev.tasky.api.ReceiptModel
import java.math.BigDecimal
import java.math.MathContext
import java.util.Locale
import java.util.UUID

/**
 * Receipt scanning without Android types (docs/API.md, "Receipt scanning"); the same rules as the web
 * client's `lib/domain/receipts.ts`.
 */
object Receipts {
    /** Photos are scaled to this long edge before upload: legible, and well under the server's 4 MB. */
    const val MAX_EDGE = 1600
    const val JPEG_QUALITY = 85
    const val CONTENT_TYPE = "image/jpeg"

    /** [width]×[height] scaled down (never up) so the long edge is at most [maxEdge]. */
    fun fitSize(width: Int, height: Int, maxEdge: Int = MAX_EDGE): Pair<Int, Int> {
        require(width > 0 && height > 0) { "empty image" }
        val scale = minOf(1.0, maxEdge.toDouble() / maxOf(width, height))
        return maxOf(1, Math.round(width * scale).toInt()) to maxOf(1, Math.round(height * scale).toInt())
    }

    /**
     * The largest power of two to decode a [width]×[height] photo with (BitmapFactory's `inSampleSize`)
     * that still leaves a long edge of at least [maxEdge], so the final scaling only ever shrinks.
     */
    fun sampleSize(width: Int, height: Int, maxEdge: Int = MAX_EDGE): Int {
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= maxEdge) sample *= 2
        return sample
    }

    /** The expense editor's fields, filled in from a scanned receipt. */
    data class Form(
        val description: String,
        val amount: String,
        val currency: String,
        val date: String,
        val lines: List<LineDraft>,
    )

    /**
     * [draft] as the expense editor's fields: the merchant (or [fallbackName]) as the description, the
     * receipt's date or [today], and every line shared by [split] (the expense's people).
     */
    fun form(
        draft: ReceiptDraft,
        split: List<String>,
        today: String,
        fallbackName: String,
        locale: Locale = Locale.getDefault(),
        key: () -> String = { UUID.randomUUID().toString() },
    ): Form {
        val currency = draft.currency.trim().uppercase(Locale.ROOT)
        return Form(
            description = draft.merchant?.trim()?.take(200)?.ifEmpty { null } ?: fallbackName,
            amount = Money.toInput(draft.total_minor, currency, locale),
            currency = currency,
            date = draft.date?.takeIf { DATE.matches(it) } ?: today,
            lines = draft.lines.map { l ->
                LineDraft(key(), null, l.name.take(ExpenseLines.MAX_NAME), Money.toInput(l.amount_minor, currency, locale), split.toList())
            },
        )
    }

    private val DATE = Regex("""\d{4}-\d{2}-\d{2}""")

    /**
     * Items minus total while a scan's mismatch ([scanMismatch]: the draft had `sum_mismatch_minor`)
     * isn't fixed; null when there's nothing to warn about.
     */
    fun mismatch(scanMismatch: Boolean, lines: List<LineInput>, totalMinor: Long?): Long? {
        if (!scanMismatch || totalMinor == null) return null
        return (lines.sumOf { it.amountMinor } - totalMinor).takeIf { it != 0L }
    }

    /** `$0.0043`, `$0.012`: a model's estimated cost per receipt, without the words around it. */
    fun costAmount(usd: Double): String {
        val text = if (usd >= 0.01) {
            String.format(Locale.ROOT, "%.3f", usd).let { if (it.endsWith('0')) it.dropLast(1) else it }
        } else {
            BigDecimal(usd).round(MathContext(2)).stripTrailingZeros().toPlainString()
        }
        return "$$text"
    }

    /** The models that aren't recommended whose name or ID contains [query] (any case), at most [limit]. */
    fun searchModels(models: List<ReceiptModel>, query: String, limit: Int = 100): List<ReceiptModel> {
        val q = query.trim().lowercase(Locale.ROOT)
        return models.asSequence().filter { !it.recommended }
            .filter { q.isEmpty() || it.name.lowercase(Locale.ROOT).contains(q) || it.id.lowercase(Locale.ROOT).contains(q) }
            .take(limit).toList()
    }

    /** [id] is set but isn't one of the recommended models (or isn't listed any more): show it as not tested. */
    fun isUntested(id: String, models: List<ReceiptModel>): Boolean =
        id.isNotEmpty() && models.none { it.recommended && it.id == id }

    /** A readable name for an OpenRouter model ID: `anthropic/claude-haiku-5.5` → `Claude Haiku 5.5`. */
    fun modelLabel(id: String): String =
        id.substringAfter('/').substringBefore(':').split('-', '_').filter(String::isNotEmpty)
            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercaseChar() } }
}
