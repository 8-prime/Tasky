package dev.tasky.android.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Details beyond the shared fixtures (docs/fixtures/cooking-*.json). */
class CookingTest {
    @Test
    fun durationOffsetsPointIntoTheText() {
        val text = "Fry 2 min. Then simmer 1 hour and 10 minutes."
        val found = StepTimers.detect(text)
        assertEquals(listOf("2 min.", "1 hour and 10 minutes"), found.map { it.text(text) })
        assertEquals(listOf(120, 4200), found.map { it.seconds })
    }

    @Test
    fun unitsDoNotMatchInsideWords() {
        assertTrue(StepTimers.detect("Add 2 hmm, 3 minced onions and 4 secret herbs.").isEmpty())
    }

    @Test
    fun sentencesHandleQuotesAndBrackets() {
        assertEquals(
            listOf("Say \"done!\"", "(Then rest.)", "Serve."),
            StepSplitter.sentences("Say \"done!\" (Then rest.) Serve."),
        )
    }

    @Test
    fun ingredientFormsKeepStemsLongEnough() {
        assertTrue("ei" in StepIngredients.forms("eier"))
        assertTrue("ei" !in StepIngredients.forms("eis"))
        assertTrue("berry" in StepIngredients.forms("berries"))
    }

    @Test
    fun blankNamesNeverMatch() {
        assertEquals(emptyList<String>(), StepIngredients.match("Stir.", listOf(StepIngredientCandidate("x", " (optional) ", null)), null))
    }
}
