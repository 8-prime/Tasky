package dev.tasky.android.sync

import dev.tasky.api.ContributionData
import dev.tasky.api.ContributionField
import dev.tasky.api.EntityData
import dev.tasky.api.EntityKind
import dev.tasky.api.ExpenseData
import dev.tasky.api.ExpenseField
import dev.tasky.api.ExpenseKind
import dev.tasky.api.ExpenseLineData
import dev.tasky.api.ExpenseLineField
import dev.tasky.api.ItemData
import dev.tasky.api.ItemField
import dev.tasky.api.Diet
import dev.tasky.api.MealData
import dev.tasky.api.MealField
import dev.tasky.api.MealIngredientData
import dev.tasky.api.MealIngredientField
import dev.tasky.api.RecipeDifficulty
import dev.tasky.api.RecipeStep
import dev.tasky.api.Op
import dev.tasky.api.OpAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class OpApplierTest {
    private var t = 0
    private fun op(id: String, action: OpAction) = Op(id, Hlc.format(1000, t++, "n"), action)
    private val milk = EntityData.Item(ItemData("Milk", "Dairy", "l"))
    private fun contribution(purchased: Boolean = false) =
        EntityData.Contribution(ContributionData(list_id = "L", item_id = "I", amount = 1.0, unit = "l", purchased = purchased, archived = false))

    @Test
    fun createSetDelete() {
        val ops = listOf(
            op("i", OpAction.Create(milk)),
            op("i", OpAction.SetItem(ItemField.Category(null))),
            op("i", OpAction.SetItem(ItemField.Name("Oat milk"))),
        )
        assertEquals(EntityData.Item(ItemData("Oat milk", null, "l")), OpApplier.materialize(null, ops, "me"))
        assertNull(OpApplier.materialize(milk, listOf(op("i", OpAction.Delete(EntityKind.Item))), "me"))
    }

    @Test
    fun expenseFieldsApply() {
        val rent = ExpenseData(
            description = "Rent", amount_minor = 100_000, currency = "EUR", date = "2026-11-01",
            paid_by = "a", split_among = listOf("a", "b"), kind = ExpenseKind.Expense,
        )
        val ops = listOf(
            op("e", OpAction.Create(EntityData.Expense(rent))),
            op("e", OpAction.SetExpense(ExpenseField.AmountMinor(120_000))),
            op("e", OpAction.SetExpense(ExpenseField.SplitAmong(listOf("b")))),
            op("e", OpAction.SetExpense(ExpenseField.Category("Home"))),
            op("e", OpAction.SetExpense(ExpenseField.PaidBy("b"))),
        )
        assertEquals(
            EntityData.Expense(rent.copy(amount_minor = 120_000, split_among = listOf("b"), category = "Home", paid_by = "b")),
            OpApplier.materialize(null, ops, "me"),
        )
    }

    @Test
    fun expenseLineFieldsApplyAndUndo() {
        val shampoo = ExpenseLineData(expense_id = "e", name = "Shampoo", amount_minor = 399, split_among = listOf("b"), position = 0)
        val ops = listOf(
            op("l", OpAction.Create(EntityData.ExpenseLine(shampoo))),
            op("l", OpAction.SetExpenseLine(ExpenseLineField.Name("Conditioner"))),
            op("l", OpAction.SetExpenseLine(ExpenseLineField.AmountMinor(-50))),
            op("l", OpAction.SetExpenseLine(ExpenseLineField.SplitAmong(listOf("a", "b")))),
            op("l", OpAction.SetExpenseLine(ExpenseLineField.Position(3))),
        )
        val after = EntityData.ExpenseLine(
            shampoo.copy(name = "Conditioner", amount_minor = -50, split_among = listOf("a", "b"), position = 3),
        )
        assertEquals(after, OpApplier.materialize(null, ops, "me"))
        assertEquals(
            OpAction.SetExpenseLine(ExpenseLineField.SplitAmong(listOf("b"))),
            OpApplier.inverse(EntityData.ExpenseLine(shampoo), OpAction.SetExpenseLine(ExpenseLineField.SplitAmong(listOf("a")))),
        )
        assertEquals(OpAction.Create(after), OpApplier.inverse(after, OpAction.Delete(EntityKind.ExpenseLine)))
    }

    @Test
    fun recipeFieldsApply() {
        val pasta = MealData(name = "Pasta", default_servings = 2, notes = "n", tags = listOf("quick"))
        val steps = listOf(RecipeStep("Boil water"), RecipeStep("Make the sauce", "Sauce"))
        val ops = listOf(
            op("m", OpAction.Create(EntityData.Meal(pasta))),
            op("m", OpAction.SetMeal(MealField.Steps(steps))),
            op("m", OpAction.SetMeal(MealField.PrepMinutes(5))),
            op("m", OpAction.SetMeal(MealField.CookMinutes(15))),
            op("m", OpAction.SetMeal(MealField.ImageUrl("https://example.com/p.jpg"))),
            op("m", OpAction.SetMeal(MealField.Tags(emptyList()))),
            op("m", OpAction.SetMeal(MealField.Course(listOf("Main")))),
            op("m", OpAction.SetMeal(MealField.Cuisine("Italian"))),
            op("m", OpAction.SetMeal(MealField.Diets(listOf(Diet.Vegan, Diet.GlutenFree)))),
            op("m", OpAction.SetMeal(MealField.Difficulty(RecipeDifficulty.Easy))),
        )
        assertEquals(
            EntityData.Meal(
                pasta.copy(
                    steps = steps, prep_minutes = 5, cook_minutes = 15, image_url = "https://example.com/p.jpg",
                    tags = emptyList(), course = listOf("Main"), cuisine = "Italian",
                    diets = listOf(Diet.Vegan, Diet.GlutenFree), difficulty = RecipeDifficulty.Easy,
                ),
            ),
            OpApplier.materialize(null, ops, "me"),
        )
        val ingredient = EntityData.MealIngredient(MealIngredientData("m", "i", section = "Dough"))
        assertEquals(
            EntityData.MealIngredient(MealIngredientData("m", "i", section = null)),
            OpApplier.apply(ingredient, OpAction.SetMealIngredient(MealIngredientField.Section(null)), "me"),
        )
    }

    @Test
    fun setOnMissingEntityIsIgnored() {
        assertNull(OpApplier.apply(null, OpAction.SetItem(ItemField.Name("x")), "me"))
    }

    @Test
    fun kindMismatchIsIgnored() {
        assertSame(milk, OpApplier.apply(milk, OpAction.SetContribution(ContributionField.Purchased(true)), "me"))
    }

    @Test
    fun purchasedByFollowsPurchased() {
        val checked = OpApplier.apply(contribution(), OpAction.SetContribution(ContributionField.Purchased(true)), "me")
        assertEquals("me", (checked as EntityData.Contribution).value.purchased_by)
        val unchecked = OpApplier.apply(checked, OpAction.SetContribution(ContributionField.Purchased(false)), "me")
        assertNull((unchecked as EntityData.Contribution).value.purchased_by)
        val created = OpApplier.apply(null, OpAction.Create(contribution(purchased = true)), "me")
        assertEquals("me", (created as EntityData.Contribution).value.purchased_by)
    }

    @Test
    fun remapItemRewritesReferences() {
        val createContribution = op("c", OpAction.Create(contribution()))
        assertEquals("T", ((OpApplier.remapItem(createContribution, "I", "T").action as OpAction.Create).value as EntityData.Contribution).value.item_id)

        val createIngredient = op("m", OpAction.Create(EntityData.MealIngredient(MealIngredientData("M", "I"))))
        assertEquals("T", ((OpApplier.remapItem(createIngredient, "I", "T").action as OpAction.Create).value as EntityData.MealIngredient).value.item_id)

        val setIngredient = op("m", OpAction.SetMealIngredient(MealIngredientField.ItemId("I")))
        assertEquals(OpAction.SetMealIngredient(MealIngredientField.ItemId("T")), OpApplier.remapItem(setIngredient, "I", "T").action)

        val setItem = op("I", OpAction.SetItem(ItemField.Category("Dairy")))
        assertEquals("T", OpApplier.remapItem(setItem, "I", "T").entity_id)

        val unrelated = op("x", OpAction.SetItem(ItemField.Category("Dairy")))
        assertSame(unrelated, OpApplier.remapItem(unrelated, "I", "T"))
    }

    @Test
    fun normalizesNamesLikeTheServer() {
        assertEquals("cherry tomatoes", normalizeName("  Cherry \t  Tomatoes "))
        assertEquals("milk", normalizeName("MILK"))
    }

    @org.junit.Test
    fun checklistEntriesAndNoteBodies() {
        val entry = dev.tasky.api.EntityData.ListEntry(
            dev.tasky.api.ListEntryData(list_id = "l", text = "Call plumber", checked = true, checked_by = "someone-else"),
        )
        // Creating attributes a pre-checked entry to me, like the server does.
        val created = OpApplier.apply(null, dev.tasky.api.OpAction.Create(entry), "me") as dev.tasky.api.EntityData.ListEntry
        org.junit.Assert.assertEquals("me", created.value.checked_by)
        val unchecked = OpApplier.apply(
            created, dev.tasky.api.OpAction.SetListEntry(dev.tasky.api.ListEntryField.Checked(false)), "me",
        ) as dev.tasky.api.EntityData.ListEntry
        org.junit.Assert.assertEquals(false to null, unchecked.value.checked to unchecked.value.checked_by)

        val note = dev.tasky.api.EntityData.List(dev.tasky.api.ListData("Ideas", dev.tasky.api.ListKind.Note, null))
        val edited = OpApplier.apply(note, dev.tasky.api.OpAction.SetList(dev.tasky.api.ListField.Body("hi")), "me")
            as dev.tasky.api.EntityData.List
        org.junit.Assert.assertEquals("hi", edited.value.body)
        org.junit.Assert.assertEquals(dev.tasky.api.ListKind.Note, edited.value.kind)
    }

    @Test
    fun inverseOfDeleteRecreatesAndOfCreateDeletes() {
        assertEquals(OpAction.Create(milk), OpApplier.inverse(milk, OpAction.Delete(EntityKind.Item)))
        assertNull("nothing to bring back", OpApplier.inverse(null, OpAction.Delete(EntityKind.Item)))
        assertEquals(OpAction.Delete(EntityKind.Item), OpApplier.inverse(null, OpAction.Create(milk)))
    }

    @Test
    fun inverseOfAFieldWriteRestoresTheOldValue() {
        assertEquals(
            OpAction.SetItem(ItemField.Name("Milk")),
            OpApplier.inverse(milk, OpAction.SetItem(ItemField.Name("Oat milk"))),
        )
        // Null and default-valued fields are restored too.
        assertEquals(
            OpAction.SetItem(ItemField.CategoryId(null)),
            OpApplier.inverse(milk, OpAction.SetItem(ItemField.CategoryId("c"))),
        )
        assertEquals(
            OpAction.SetContribution(ContributionField.Archived(false)),
            OpApplier.inverse(contribution(purchased = true), OpAction.SetContribution(ContributionField.Archived(true))),
        )
        assertNull(OpApplier.inverse(null, OpAction.SetItem(ItemField.Name("x"))))
    }

    @Test
    fun applyingTheInversesInReverseRestoresTheState() {
        val actions = listOf(
            OpAction.SetContribution(ContributionField.Purchased(true)),
            OpAction.SetContribution(ContributionField.Archived(true)),
            OpAction.Delete(EntityKind.Contribution),
        )
        val before = contribution()
        var state: EntityData? = before
        val undo = actions.map { a -> OpApplier.inverse(state, a)!!.also { state = OpApplier.apply(state, a, "me") } }
        assertNull(state)
        assertEquals(before, undo.asReversed().fold(state) { s, a -> OpApplier.apply(s, a, "me") })
    }
}
