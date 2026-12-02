package dev.tasky.android.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Android compiles regexes with ICU, which reads a character class starting with `[:` (or `[^:`) as a
 * POSIX class like `[:alpha:]` and throws `PatternSyntaxException` at runtime. The JVM running unit tests
 * accepts the same pattern, so tests can't catch it by compiling. This scans the app sources instead
 * (0.4.0 crashed on every meal page because `Recipe.NUMBERING` contained `[:.)\-–]`).
 */
class IcuRegexSafetyTest {
    private val colonClass = Regex("""(?<!\\)\[\^?:(?![a-zA-Z]+:])""")

    @Test
    fun noCharacterClassStartsWithAColon() {
        val root = File("src/main/java")
        assertTrue("sources not found from ${File(".").absolutePath}", root.isDirectory)
        val offenders = root.walk().filter { it.extension == "kt" }.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                if (line.trimStart().startsWith("//")) null
                else colonClass.find(line)?.let { "${file.path}:${i + 1}: ${line.trim()}" }
            }
        }.toList()
        assertEquals("character classes starting with ':' crash on Android (ICU):\n" + offenders.joinToString("\n"), emptyList<String>(), offenders)
    }

    @Test
    fun stepNumberingStillAcceptsAColon() {
        assertEquals(listOf("Fry them."), Recipe.splitPastedSteps("Step 3: Fry them."))
        assertEquals(listOf("Fry them."), Recipe.splitPastedSteps("Schritt 3 – Fry them."))
    }
}
