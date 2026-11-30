package dev.tasky.android.domain

import dev.tasky.android.data.db.ListEntryRow

/**
 * Plain text of a list or note for sharing to other apps: the title, a blank line, then the content.
 *
 * Lists show open items as `- item` and checked ones as `- [x] item` after them.
 */
object ShareText {
    /** A note: its body as-is. */
    fun note(title: String, body: String?): String = compose(title, body.orEmpty().trimEnd())

    /** A checklist: unchecked entries, then checked ones, each keeping its order. */
    fun checklist(title: String, entries: List<ListEntryRow>): String {
        val (checked, open) = entries.partition { it.checked }
        val lines = open.map { "- ${it.text}" } + checked.map { "- [x] ${it.text}" }
        return compose(title, lines.joinToString("\n"))
    }

    /**
     * A grocery list: open lines under their category headers (named [otherCategory] for no category),
     * with their open amounts; then checked lines.
     */
    fun grocery(title: String, groups: List<CategoryGroup>, checked: List<ListLine>, otherCategory: String): String {
        val sections = groups.map { group ->
            val header = group.category?.name ?: otherCategory
            (listOf(header) + group.lines.map { "- ${openLine(it)}" }).joinToString("\n")
        } + listOfNotNull(checked.takeIf { it.isNotEmpty() }?.joinToString("\n") { "- [x] ${it.name}" })
        return compose(title, sections.joinToString("\n\n"))
    }

    private fun openLine(line: ListLine): String {
        val amounts = Units.format(line.open)
        return if (amounts.isEmpty()) line.name else "${line.name} ($amounts)"
    }

    private fun compose(title: String, content: String): String =
        if (content.isBlank()) title.trim() else "${title.trim()}\n\n$content"
}
