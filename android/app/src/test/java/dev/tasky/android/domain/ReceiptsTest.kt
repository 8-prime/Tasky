package dev.tasky.android.domain

import dev.tasky.android.api.TaskyJson
import dev.tasky.android.ui.expenses.parseLines
import dev.tasky.api.ReceiptDraft
import dev.tasky.api.ReceiptDraftLine
import dev.tasky.api.ReceiptModel
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class ReceiptsTest {
    private val ids = sequence { var i = 0; while (true) yield("k${i++}") }.iterator()
    private fun key() = ids.next()

    @Test
    fun fitSizeShrinksTheLongEdgeAndNeverEnlarges() {
        assertEquals(1200 to 1600, Receipts.fitSize(3000, 4000))
        assertEquals(1600 to 1200, Receipts.fitSize(4000, 3000))
        assertEquals(1600 to 1580, Receipts.fitSize(1620, 1600))
        assertEquals(800 to 600, Receipts.fitSize(800, 600))
        assertEquals(1600 to 1600, Receipts.fitSize(1600, 1600))
        // A long, thin receipt keeps at least a pixel.
        assertEquals(1 to 1600, Receipts.fitSize(10, 40_000))
    }

    @Test
    fun sampleSizeDecodesLargePhotosSmallerButNeverBelowTheTarget() {
        assertEquals(1, Receipts.sampleSize(1500, 1480))
        assertEquals(1, Receipts.sampleSize(3199, 2000))
        assertEquals(2, Receipts.sampleSize(3200, 2400))
        assertEquals(2, Receipts.sampleSize(4000, 3000))
        assertEquals(4, Receipts.sampleSize(3000, 6400))
        for ((w, h) in listOf(4000 to 3000, 9000 to 12000, 1601 to 900)) {
            val s = Receipts.sampleSize(w, h)
            assertTrue("$w×$h / $s", maxOf(w, h) / s >= Receipts.MAX_EDGE)
        }
    }

    private val draft = ReceiptDraft(
        merchant = "  REWE  ",
        date = "2026-11-28",
        currency = "eur",
        total_minor = 1290,
        lines = listOf(ReceiptDraftLine("STEAKHUEFTE", 1016), ReceiptDraftLine("PFAND", 25), ReceiptDraftLine("LEERGUT", -125)),
        sum_mismatch_minor = -374,
    )

    @Test
    fun draftFillsTheEditorWithEveryLineSharedByTheExpensesPeople() {
        val form = Receipts.form(draft, listOf("a", "b"), "2026-12-09", "Receipt", Locale.US, ::key)
        assertEquals("REWE", form.description)
        assertEquals("12.90", form.amount)
        assertEquals("EUR", form.currency)
        assertEquals("2026-11-28", form.date)
        assertEquals(
            listOf(
                LineDraft("k0", null, "STEAKHUEFTE", "10.16", listOf("a", "b")),
                LineDraft("k1", null, "PFAND", "0.25", listOf("a", "b")),
                LineDraft("k2", null, "LEERGUT", "-1.25", listOf("a", "b")),
            ),
            form.lines,
        )
    }

    @Test
    fun missingMerchantAndDateFallBackToReceiptAndToday() {
        val form = Receipts.form(draft.copy(merchant = " ", date = null), listOf("a"), "2026-12-09", "Receipt", Locale.US, ::key)
        assertEquals("Receipt", form.description)
        assertEquals("2026-12-09", form.date)
        assertEquals("2026-12-09", Receipts.form(draft.copy(date = "28.11.2026"), listOf("a"), "2026-12-09", "Receipt", Locale.US, ::key).date)
        assertEquals("Receipt", Receipts.form(draft.copy(merchant = null), listOf("a"), "2026-12-09", "Receipt", Locale.US, ::key).description)
    }

    @Test
    fun amountsUseTheLocalesDecimalSeparatorAndLongNamesAreCut() {
        val form = Receipts.form(
            draft.copy(lines = listOf(ReceiptDraftLine("X".repeat(250), 199))),
            listOf("a"), "2026-12-09", "Receipt", Locale.GERMANY, ::key,
        )
        assertEquals("12,90", form.amount)
        assertEquals("1,99", form.lines.single().amount)
        assertEquals(ExpenseLines.MAX_NAME, form.lines.single().name.length)
        // Currencies without minor units.
        assertEquals("1290", Receipts.form(draft.copy(currency = "JPY"), listOf("a"), "2026-12-09", "R", Locale.US, ::key).amount)
    }

    /** The bundled REWE receipt (the server's ground truth): 44 lines that add up to €98.65. */
    @Test
    fun fixtureReceiptBecomesFortyFourValidLinesAddingUpToTheTotal() {
        var dir: File? = File(System.getProperty("user.dir")!!).absoluteFile
        var file: File? = null
        while (dir != null && file == null) {
            file = File(dir, "server/crates/tasky-server/tests/fixtures/receipts/rewe-bremen.json").takeIf { it.isFile }
            dir = dir.parentFile
        }
        val json = TaskyJson.parseToJsonElement(file!!.readText()).jsonObject
        val fixture = ReceiptDraft(
            merchant = "REWE",
            date = json["date"]!!.jsonPrimitive.content,
            currency = json["currency"]!!.jsonPrimitive.content,
            total_minor = json["total_minor"]!!.jsonPrimitive.long,
            lines = json["lines"]!!.jsonArray.map { l -> ReceiptDraftLine(l.jsonArray[0].jsonPrimitive.content, l.jsonArray[1].jsonPrimitive.long) },
        )
        for (locale in listOf(Locale.US, Locale.GERMANY)) {
            val previous = Locale.getDefault()
            Locale.setDefault(locale) // the editor parses with the device's locale
            try {
                val form = Receipts.form(fixture, listOf("a", "b"), "2026-12-09", "Receipt", locale, ::key)
                val parsed = parseLines(form.lines, form.currency)
                assertEquals(44, parsed.valid.size)
                assertTrue(parsed.invalid.isEmpty())
                assertEquals(9865L, parsed.valid.sumOf { it.amountMinor })
                assertEquals(9865L, Money.parse(form.amount, form.currency))
                assertNull(Receipts.mismatch(true, parsed.valid, 9865L))
            } finally {
                Locale.setDefault(previous)
            }
        }
    }

    @Test
    fun mismatchWarnsUntilTheLinesAddUp() {
        val lines = listOf(LineInput(null, "A", 1016, listOf("a")), LineInput(null, "B", -125, listOf("a")))
        assertEquals(-399L, Receipts.mismatch(true, lines, 1290))
        assertEquals(10L, Receipts.mismatch(true, lines, 881))
        assertNull(Receipts.mismatch(true, lines, 891))
        // Only after a scan that reported one, and only with a valid total.
        assertNull(Receipts.mismatch(false, lines, 1290))
        assertNull(Receipts.mismatch(true, lines, null))
    }

    @Test
    fun costsReadLikeTheWebClient() {
        assertEquals("$0.0043", Receipts.costAmount(0.0043))
        assertEquals("$0.0011", Receipts.costAmount(0.00106))
        assertEquals("$0.012", Receipts.costAmount(0.012))
        assertEquals("$0.25", Receipts.costAmount(0.25))
        assertEquals("$0.123", Receipts.costAmount(0.1234))
    }

    @Test
    fun modelLabelsAreReadable() {
        assertEquals("Claude Haiku 5.5", Receipts.modelLabel("anthropic/claude-haiku-5.5"))
        assertEquals("Gemini 3.5 Flash Lite", Receipts.modelLabel("google/gemini-3.5-flash-lite"))
        assertEquals("Qwen4 35b A3b", Receipts.modelLabel("qwen/qwen4-35b-a3b"))
        assertEquals("Model", Receipts.modelLabel("model:beta"))
    }

    private val models = listOf(
        ReceiptModel("anthropic/claude-haiku-5.5", "Claude Haiku 5.5", true, "google/gemini-3.5-flash-lite", 0.0105),
        ReceiptModel("google/gemini-3.5-flash-lite", "Gemini 3.5 Flash Lite", true, "anthropic/claude-haiku-5.5", 0.0011),
        ReceiptModel("openai/gpt-6-luna", "GPT-6 Luna", false, null, 0.02),
        ReceiptModel("mistral/pixtral-large", "Pixtral Large", false, null, null),
    )

    @Test
    fun otherModelsAreSearchedByNameOrIdWithoutTheRecommendedOnes() {
        assertEquals(listOf("openai/gpt-6-luna", "mistral/pixtral-large"), Receipts.searchModels(models, " ").map { it.id })
        assertEquals(listOf("openai/gpt-6-luna"), Receipts.searchModels(models, "LUNA").map { it.id })
        assertEquals(listOf("mistral/pixtral-large"), Receipts.searchModels(models, "mistral/").map { it.id })
        assertTrue(Receipts.searchModels(models, "claude").isEmpty())
        assertEquals(1, Receipts.searchModels(models, "", limit = 1).size)
    }

    @Test
    fun onlyRecommendedModelsCountAsTested() {
        assertFalse(Receipts.isUntested("anthropic/claude-haiku-5.5", models))
        assertFalse(Receipts.isUntested("", models))
        assertTrue(Receipts.isUntested("openai/gpt-6-luna", models))
        assertTrue(Receipts.isUntested("gone/model", models))
    }
}
