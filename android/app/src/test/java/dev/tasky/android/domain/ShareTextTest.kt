package dev.tasky.android.domain

import dev.tasky.android.data.db.CategoryRow
import dev.tasky.android.data.db.ContributionRow
import dev.tasky.android.data.db.ItemRow
import dev.tasky.android.data.db.ListEntryRow
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareTextTest {
    @Test
    fun noteSharesBodyAsIs() {
        assertEquals("Ideas\n\nFirst line\n  indented\n\nlast", ShareText.note("Ideas", "First line\n  indented\n\nlast\n"))
        assertEquals("Empty", ShareText.note("Empty", null))
        assertEquals("Empty", ShareText.note("Empty", "  \n"))
    }

    @Test
    fun checklistListsOpenEntriesThenChecked() {
        val entries = listOf(
            ListEntryRow("1", "L", "Call mum", checked = true, checkedBy = "u1"),
            ListEntryRow("2", "L", "Pay rent", checked = false, checkedBy = null),
            ListEntryRow("3", "L", "Water plants", checked = false, checkedBy = null),
        )
        assertEquals(
            "Todo\n\n- Pay rent\n- Water plants\n- [x] Call mum",
            ShareText.checklist("Todo", entries),
        )
        assertEquals("Todo", ShareText.checklist("Todo", emptyList()))
    }

    @Test
    fun groceryGroupsByCategoryWithAmounts() {
        val produce = CategoryRow("c-produce", "Fruit & vegetables", "produce")
        val dairy = CategoryRow("c-dairy", "Dairy & eggs", "dairy")
        val categories = CategoryIndex(listOf(produce, dairy))
        val items = listOf(
            ItemRow("tom", "Tomatoes", "tomatoes", "g", categoryId = produce.id),
            ItemRow("milk", "Milk", "milk", "l", categoryId = dairy.id),
            ItemRow("cheese", "Cheese", "cheese", null, categoryId = dairy.id),
            ItemRow("thing", "Thingamajig", "thingamajig", null),
        ).associateBy { it.id }
        var n = 0
        fun c(item: String, amount: Double?, unit: String?, purchased: Boolean = false) =
            ContributionRow("c${n++}", "L", item, amount, unit, null, null, purchased, if (purchased) "u1" else null, false)

        val lines = ShoppingList.lines(
            listOf(
                c("tom", 500.0, "g"),
                c("tom", 2.0, "pcs"),
                c("milk", 1.0, "l"),
                c("thing", null, null),
                c("cheese", 200.0, "g", purchased = true),
            ),
            items,
            categories,
        )
        val text = ShareText.grocery("Weekly", ShoppingList.groups(lines), lines.filter { it.checked }, "Other")
        assertEquals(
            """
            Weekly

            Fruit & vegetables
            - Tomatoes (500 g + 2 pcs)

            Dairy & eggs
            - Milk (1 l)

            Other
            - Thingamajig

            - [x] Cheese
            """.trimIndent(),
            text,
        )
        assertEquals("Weekly", ShareText.grocery("Weekly", emptyList(), emptyList(), "Other"))
    }
}
