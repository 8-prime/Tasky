package dev.tasky.android.domain

import java.text.Normalizer

/*
 * Logic behind cooking mode: durations in step text, the ingredients a step mentions, and
 * splitting long steps for display. Shared with the web client and pinned down by
 * docs/fixtures/cooking-*.json (read by CookingFixtureTest); change both together.
 */

/** A duration found in step text: [start, end) in the original text, its length and a timer name. */
data class StepDuration(val start: Int, val end: Int, val seconds: Int, val name: String) {
    fun text(of: String): String = of.substring(start, end)
}

object StepTimers {
    private const val NUM = """(?:\d+(?:[.,]\d+)?\s?[½¼¾⅓⅔]?|[½¼¾⅓⅔])"""
    private const val HOURS = """hours?|hrs?\.?|h|stunden?|std\.?"""
    private const val MINUTES = """minutes?|minuten?|mins?\.?"""
    private const val SECONDS = """seconds?|secs?\.?|sekunden?|sek\.?"""

    /** One amount + unit; a range (`5-7`, `5 to 7`, `5 bis 7`) keeps both numbers. */
    private val PART = Regex(
        """(?<![\p{L}\p{N}.,])($NUM)(?:\s*(?:-|–|—|to|bis|or|oder)\s*($NUM))?\s*-?\s*($HOURS|$MINUTES|$SECONDS)(?![\p{L}\p{N}])""",
        RegexOption.IGNORE_CASE,
    )

    /** Words for "half an hour" / "an hour" without a number. */
    private val WORDS = Regex(
        """(?<![\p{L}])(half an hour|an hour|a half hour|eine halbe stunde|einer halben stunde|eine stunde|einer stunde)(?![\p{L}])""",
        RegexOption.IGNORE_CASE,
    )

    /** What may stand between two parts of one duration: `1 hour 15 minutes`, `1 Stunde und 15 Minuten`. */
    private val JOINER = Regex("""\s*(?:,|and|und|&)?\s*""", RegexOption.IGNORE_CASE)

    private data class Part(val start: Int, val end: Int, val seconds: Double, val unitRank: Int)

    private fun number(text: String): Double {
        val t = text.replace(" ", "")
        val fraction = when (t.lastOrNull()) {
            '½' -> 0.5
            '¼' -> 0.25
            '¾' -> 0.75
            '⅓' -> 1.0 / 3
            '⅔' -> 2.0 / 3
            else -> null
        }
        val whole = (if (fraction != null) t.dropLast(1) else t).replace(',', '.')
        return (whole.toDoubleOrNull() ?: 0.0) + (fraction ?: 0.0)
    }

    /** 2 = hours, 1 = minutes, 0 = seconds. */
    private fun unitRank(unit: String): Int {
        val u = unit.lowercase().trimEnd('.')
        return when {
            u.startsWith("h") || u.startsWith("st") -> 2
            u.startsWith("m") -> 1
            else -> 0
        }
    }

    private fun parts(text: String): List<Part> {
        val found = mutableListOf<Part>()
        for (m in PART.findAll(text)) {
            val upper = m.groupValues[2].ifEmpty { m.groupValues[1] }
            val rank = unitRank(m.groupValues[3])
            val factor = when (rank) { 2 -> 3600.0; 1 -> 60.0; else -> 1.0 }
            found += Part(m.range.first, m.range.last + 1, number(upper) * factor, rank)
        }
        for (m in WORDS.findAll(text)) {
            val half = m.value.contains("half", true) || m.value.contains("halb", true)
            found += Part(m.range.first, m.range.last + 1, if (half) 1800.0 else 3600.0, 2)
        }
        return found.sortedBy { it.start }
    }

    /**
     * Durations in [text], in order. Ranges use the upper bound (`5-7 Minuten` → 7 min), parts
     * with falling units are joined (`1 hour 15 minutes` → 75 min). Zero-length durations are dropped.
     */
    fun detect(text: String): List<StepDuration> {
        val merged = mutableListOf<Part>()
        for (p in parts(text)) {
            val last = merged.lastOrNull()
            if (last != null && p.start < last.end) continue
            if (last != null && p.unitRank < last.unitRank && JOINER.matches(text.substring(last.end, p.start))) {
                merged[merged.lastIndex] = Part(last.start, p.end, last.seconds + p.seconds, p.unitRank)
            } else {
                merged += p
            }
        }
        return merged.map { Math.round(it.seconds).toInt() to it }
            .filter { (s, _) -> s > 0 }
            .map { (s, p) -> StepDuration(p.start, p.end, s, timerName(text, p.start, p.end)) }
    }

    /** Words left out of timer names: articles, prepositions and fillers (English and German). */
    val FILLER = setOf(
        "the", "a", "an", "for", "about", "approx", "approximately", "another", "further", "more", "of", "to", "at",
        "on", "with", "in", "into", "over", "under", "it", "them", "least", "der", "die", "das", "den", "dem", "des",
        "ein", "eine", "einen", "einem", "einer", "für", "ca", "etwa", "ungefähr", "weitere", "weiteren", "noch", "zu",
        "bei", "auf", "mit", "im", "ins", "am", "es", "sie", "lang", "lange", "mindestens", "nochmals",
    )

    /** Words that end a clause for timer names, like `,` `;` `:` do. */
    val CLAUSE_WORDS = setOf("and", "und", "then", "dann", "or", "oder", "until", "bis", "while", "während")

    private val TOKEN = Regex("""[\p{L}][\p{L}'’-]*|[,;:]""")

    /**
     * A short name for a timer from the clause the duration is in: the words before it, back to
     * `,` `;` `:`, a clause word ([CLAUSE_WORDS]) or the sentence start; without fillers
     * ([FILLER]), one-letter words and unit words (`Simmer the sauce for 10 minutes` → `Simmer
     * sauce`). With fewer than two words, the words after the duration up to the next such stop
     * are added (`Den Reis 10 Minuten kochen` → `Reis kochen`). At most three words, the first
     * upper-cased; empty when there are none.
     */
    fun timerName(text: String, start: Int, end: Int): String {
        val boundaries = StepSplitter.boundaries(text)
        val sentenceStart = boundaries.lastOrNull { it <= start } ?: 0
        val sentenceEnd = boundaries.firstOrNull { it > start } ?: text.length
        fun clause(tokens: List<String>) = tokens.takeWhile { t -> t !in setOf(",", ";", ":") && t.lowercase() !in CLAUSE_WORDS }
            .filter { w -> w.length > 1 && w.lowercase() !in FILLER && !unitWord(w) }
        val before = clause(TOKEN.findAll(text.substring(sentenceStart, start)).map { it.value }.toList().asReversed()).asReversed()
        val after = clause(TOKEN.findAll(text.substring(end, maxOf(end, sentenceEnd))).map { it.value }.toList())
        val picked = (if (before.size >= 2) before else before + after).take(3)
        return picked.joinToString(" ").replaceFirstChar { it.titlecase() }
    }

    private val UNIT_WORD = Regex("""^(?:$HOURS|$MINUTES|$SECONDS)$""", RegexOption.IGNORE_CASE)
    private fun unitWord(w: String) = UNIT_WORD.matches(w)
}

object StepSplitter {
    /** Steps longer than this (or with 3+ sentences and longer than [SHORT]) are split for display. */
    const val LONG = 300
    const val SHORT = 160

    /** Words that end with a period without ending a sentence (compared folded, without dots). */
    private val ABBREVIATIONS = setOf(
        "ca", "zb", "bzw", "evtl", "ggf", "usw", "etc", "eg", "ie", "vs", "approx", "min", "mins", "sek", "sec", "std",
        "hr", "hrs", "tbsp", "tsp", "el", "tl", "msp", "pkg", "pck", "gr", "nr", "no", "dr", "st", "mr", "mrs", "ms",
        "max", "mind", "geh", "gestr", "u", "o", "inkl", "incl", "oz", "lb", "lbs", "fl", "pt", "qt", "deg",
    )

    private val END = Regex("""[.!?…]+["'”’)\]]*(?=\s+["'“‘(\[]?[\p{Lu}\p{N}])""")

    /**
     * Indices where sentences start (always including 0). A sentence ends at `.`, `!`, `?` or `…`
     * followed by space and an uppercase letter or digit, unless the word before is an
     * abbreviation (`ca.`, `z.B.`, `e.g.`, `Min.`), a single letter, or a bare number (`3. Tag`).
     */
    fun boundaries(text: String): List<Int> {
        val out = mutableListOf(0)
        for (m in END.findAll(text)) {
            if (m.value.startsWith(".") && !endsSentence(text, m.range.first)) continue
            var i = m.range.last + 1
            while (i < text.length && text[i].isWhitespace()) i++
            out += i
        }
        return out
    }

    private fun endsSentence(text: String, dot: Int): Boolean {
        var s = dot
        while (s > 0 && !text[s - 1].isWhitespace() && text[s - 1] != '(') s--
        val word = text.substring(s, dot)
        if (word.isEmpty()) return true
        if (word.contains('.')) return false // z.B, e.g, u.a
        if (word.all { it.isDigit() }) return false // ordinals: "am 3. Tag"
        val folded = fold(word).filter { it.isLetter() }
        if (folded.length == 1) return false
        return folded !in ABBREVIATIONS
    }

    fun sentences(text: String): List<String> {
        val b = boundaries(text) + text.length
        return b.zipWithNext { a, c -> text.substring(a, c).trim() }.filter { it.isNotEmpty() }
    }

    /**
     * A step as shown in cooking mode: unchanged when it is short, otherwise sentences packed into
     * sub-steps of at most two sentences and about [LONG] characters each (a longer sentence
     * stays whole).
     */
    fun split(text: String): List<String> {
        val t = text.trim()
        val sentences = sentences(t)
        if (sentences.size < 2) return listOf(t)
        if (t.length <= LONG && !(sentences.size >= 3 && t.length > SHORT)) return listOf(t)
        val out = mutableListOf<String>()
        var current = mutableListOf<String>()
        for (s in sentences) {
            val len = current.sumOf { it.length + 1 } + s.length
            if (current.isNotEmpty() && (current.size >= 2 || len > LONG)) {
                out += current.joinToString(" ")
                current = mutableListOf()
            }
            current += s
        }
        if (current.isNotEmpty()) out += current.joinToString(" ")
        return out
    }
}

/** An ingredient a step can mention. */
data class StepIngredientCandidate(val id: String, val name: String, val section: String?)

object StepIngredients {
    /** Lowercase ASCII-ish words: diacritics dropped, ß → ss, punctuation as spaces. */
    internal fun words(text: String): List<String> =
        Normalizer.normalize(text.lowercase().replace("ß", "ss"), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotEmpty() }

    /** The part of an item name that is matched: without `(…)` and anything after a comma. */
    internal fun core(name: String): String = name.replace(Regex("\\([^)]*\\)"), " ").substringBefore(',')

    /**
     * A word and its singular guesses: English `-s`, `-es`, `-ies` → `-y`; German `-n`, `-en`,
     * `-e`, `-er`, `-s`. Stems stay at least three letters long (`-er` two: Ei/Eier).
     */
    internal fun forms(word: String): Set<String> = buildSet {
        add(word)
        fun strip(suffix: String, replacement: String = "", minStem: Int = 3) {
            if (word.endsWith(suffix) && word.length - suffix.length >= minStem) add(word.dropLast(suffix.length) + replacement)
        }
        strip("ies", "y")
        strip("es")
        strip("s")
        strip("en")
        strip("n")
        strip("e")
        strip("er", minStem = 2)
    }

    private fun same(a: String, b: String): Boolean = a == b || forms(a).any { it in forms(b) }

    /**
     * The ingredients [text] mentions, in order of first mention. Names match whole words,
     * ignoring case, accents and simple plurals; longer names win (`olive oil` takes those words
     * before `oil` is looked for). When several ingredients have the same name and some are in
     * the step's [section], only those count.
     */
    fun match(text: String, ingredients: List<StepIngredientCandidate>, section: String?): List<String> {
        val words = words(text)
        val used = BooleanArray(words.size)
        val named = ingredients.map { it to words(core(it.name)) }.filter { it.second.isNotEmpty() }
        val byName = named.groupBy { it.second.joinToString(" ") }
        val order = byName.entries.sortedWith(
            compareByDescending<Map.Entry<String, List<Pair<StepIngredientCandidate, List<String>>>>> { it.value[0].second.size }
                .thenByDescending { it.key.length },
        )
        val firstAt = mutableListOf<Pair<Int, StepIngredientCandidate>>()
        for ((_, group) in order) {
            val name = group[0].second
            var first = -1
            var i = 0
            while (i + name.size <= words.size) {
                val hit = name.indices.all { k -> !used[i + k] && same(words[i + k], name[k]) }
                if (hit) {
                    if (first < 0) first = i
                    for (k in name.indices) used[i + k] = true
                    i += name.size
                } else i++
            }
            if (first < 0) continue
            val wanted = section?.trim()?.ifEmpty { null }?.let(::fold)
            val inSection = group.filter { (c, _) -> wanted != null && c.section?.let(::fold) == wanted }
            (inSection.ifEmpty { group }).forEach { (c, _) -> firstAt += first to c }
        }
        val pos = ingredients.withIndex().associate { (i, c) -> c.id to i }
        return firstAt.sortedWith(compareBy({ it.first }, { pos[it.second.id] })).map { it.second.id }.distinct()
    }
}
