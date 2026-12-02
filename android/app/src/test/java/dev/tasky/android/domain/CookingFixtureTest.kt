package dev.tasky.android.domain

import dev.tasky.android.api.TaskyJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Runs docs/fixtures/cooking-*.json, the cooking-mode cases shared with the web client (see
 * docs/fixtures/README.md). A failure here means the platforms would disagree.
 */
class CookingFixtureTest {
    private fun cases(name: String): List<JsonObject> {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val f = File(dir, "docs/fixtures/$name")
            if (f.isFile) return TaskyJson.parseToJsonElement(f.readText()).jsonObject["cases"]!!.jsonArray.map { it.jsonObject }
            dir = dir.parentFile
        }
        error("docs/fixtures/$name not found above ${System.getProperty("user.dir")}")
    }

    private fun JsonElement?.textOrNull(): String? = if (this == null || this is JsonNull) null else jsonPrimitive.content

    @Test
    fun timers() {
        val all = cases("cooking-timers.json")
        assertTrue(all.size >= 20)
        for (c in all) {
            val text = c["text"]!!.jsonPrimitive.content
            val expected = c["expected"]!!.jsonArray.map {
                val o = it.jsonObject
                Triple(o["match"]!!.jsonPrimitive.content, o["seconds"]!!.jsonPrimitive.int, o["name"]!!.jsonPrimitive.content)
            }
            val actual = StepTimers.detect(text).map { Triple(it.text(text), it.seconds, it.name) }
            assertEquals("timers in: $text", expected, actual)
        }
    }

    @Test
    fun stepIngredients() {
        val all = cases("cooking-step-ingredients.json")
        assertTrue(all.size >= 10)
        for (c in all) {
            val ingredients = c["ingredients"]!!.jsonArray.map {
                val o = it.jsonObject
                StepIngredientCandidate(o["id"]!!.jsonPrimitive.content, o["name"]!!.jsonPrimitive.content, o["section"].textOrNull())
            }
            val expected = c["expected"]!!.jsonArray.map { it.jsonPrimitive.content }
            val actual = StepIngredients.match(c["text"]!!.jsonPrimitive.content, ingredients, c["section"].textOrNull())
            assertEquals(c["name"]!!.jsonPrimitive.content, expected, actual)
        }
    }

    @Test
    fun stepSplit() {
        val all = cases("cooking-step-split.json")
        assertTrue(all.size >= 8)
        for (c in all) {
            val expected = c["expected"]!!.jsonArray.map { it.jsonPrimitive.content }
            assertEquals(c["name"]!!.jsonPrimitive.content, expected, StepSplitter.split(c["text"]!!.jsonPrimitive.content))
        }
    }
}
