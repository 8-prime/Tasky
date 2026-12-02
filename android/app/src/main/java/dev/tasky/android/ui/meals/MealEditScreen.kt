package dev.tasky.android.ui.meals

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Title
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.tasky.android.R
import dev.tasky.android.api.TaskyJson
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.ItemRow
import dev.tasky.android.data.db.MealIngredientRow
import dev.tasky.android.data.db.MealRow
import dev.tasky.android.data.db.courseList
import dev.tasky.android.data.db.dietList
import dev.tasky.android.data.db.recipeDifficulty
import dev.tasky.android.data.db.stepList
import dev.tasky.android.data.db.tagList
import dev.tasky.android.domain.Recipe
import dev.tasky.android.domain.SUGGESTED_COURSES
import dev.tasky.android.domain.Units
import dev.tasky.android.domain.fold
import dev.tasky.android.ui.TaskySnackbarHost
import dev.tasky.android.ui.components.AmountField
import dev.tasky.android.ui.components.EntryDialog
import dev.tasky.android.ui.components.ItemNameField
import dev.tasky.android.ui.components.SuggestionField
import dev.tasky.android.ui.components.TaskyTopAppBar
import dev.tasky.android.ui.components.TextLine
import dev.tasky.android.ui.components.UnitField
import dev.tasky.api.Diet
import dev.tasky.api.RecipeDifficulty
import dev.tasky.api.RecipeStep
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

private sealed interface IngredientDialog {
    data object New : IngredientDialog
    data class Edit(val row: MealIngredientRow, val itemName: String) : IngredientDialog
}

private val StepsSaver = Saver<List<RecipeStep>, String>(
    save = { TaskyJson.encodeToString(ListSerializer(RecipeStep.serializer()), it) },
    restore = { TaskyJson.decodeFromString(ListSerializer(RecipeStep.serializer()), it) },
)
private val StringsSaver = Saver<List<String>, String>(
    save = { TaskyJson.encodeToString(ListSerializer(String.serializer()), it) },
    restore = { TaskyJson.decodeFromString(ListSerializer(String.serializer()), it) },
)
private val DietsSaver = Saver<Set<Diet>, String>(
    save = { d -> d.joinToString(",") { it.string } },
    restore = { s -> s.split(',').mapNotNull { code -> Diet.entries.firstOrNull { it.string == code } }.toSet() },
)

/** The editor's form as a repository input (not yet cleaned). */
private fun MealRow.toInput() = TaskyRepository.MealInput(
    name, defaultServings, notes, url, stepList, prepMinutes, cookMinutes, imageUrl, tagList, courseList, cuisine, dietList, recipeDifficulty,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MealEditScreen(vm: MealEditViewModel, onClose: () -> Unit) {
    val s by vm.state.collectAsState()
    var ingredientDialog by remember { mutableStateOf<IngredientDialog?>(null) }
    var pasting by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(s.gone) { if (s.gone) onClose() }

    // Form state, filled once the meal has loaded.
    var loadedFor by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var servings by rememberSaveable { mutableStateOf("2") }
    var notes by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var imageUrl by rememberSaveable { mutableStateOf("") }
    var prep by rememberSaveable { mutableStateOf("") }
    var cook by rememberSaveable { mutableStateOf("") }
    var cuisine by rememberSaveable { mutableStateOf("") }
    var difficulty by rememberSaveable { mutableStateOf<RecipeDifficulty?>(null) }
    var steps by rememberSaveable(stateSaver = StepsSaver) { mutableStateOf(emptyList()) }
    var tags by rememberSaveable(stateSaver = StringsSaver) { mutableStateOf(emptyList()) }
    var courses by rememberSaveable(stateSaver = StringsSaver) { mutableStateOf(emptyList()) }
    var diets by rememberSaveable(stateSaver = DietsSaver) { mutableStateOf(emptySet()) }
    /** Steps whose section field is shown (by index), even while it's still empty. */
    var headingOpen by rememberSaveable(stateSaver = StringsSaver) { mutableStateOf(emptyList()) }
    val meal = s.meal
    LaunchedEffect(meal?.id) {
        if (meal != null && loadedFor != meal.id) {
            loadedFor = meal.id
            name = meal.name
            servings = meal.defaultServings.toString()
            notes = meal.notes.orEmpty()
            url = meal.url.orEmpty()
            imageUrl = meal.imageUrl.orEmpty()
            prep = meal.prepMinutes?.toString().orEmpty()
            cook = meal.cookMinutes?.toString().orEmpty()
            cuisine = meal.cuisine.orEmpty()
            difficulty = meal.recipeDifficulty
            steps = meal.stepList
            tags = meal.tagList
            courses = meal.courseList
            diets = meal.dietList.toSet()
        }
    }
    val servingsValue = servings.trim().toIntOrNull()?.takeIf { it in 1..1000 }
    val prepValue = Recipe.parseMinutes(prep)
    val cookValue = Recipe.parseMinutes(cook)
    val input = TaskyRepository.MealInput(
        name = name, defaultServings = servingsValue ?: 0, notes = notes, url = url, steps = steps,
        prepMinutes = prepValue.getOrNull(), cookMinutes = cookValue.getOrNull(), imageUrl = imageUrl,
        tags = Recipe.cleanList(tags), course = Recipe.cleanList(courses), cuisine = cuisine, diets = diets.toList(), difficulty = difficulty,
    )
    val dirty = meal == null || input.cleaned() != meal.toInput().cleaned()
    val valid = name.isNotBlank() && servingsValue != null && prepValue.isSuccess && cookValue.isSuccess

    Scaffold(
        topBar = {
            TaskyTopAppBar(
                title = { Text(stringResource(if (s.mealId == null) R.string.meals_new else R.string.meals_edit)) },
                navigationIcon = {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                },
                actions = {
                    if (meal != null) {
                        IconButton(onClick = vm::delete) { Icon(Icons.Filled.Delete, stringResource(R.string.meals_delete)) }
                    }
                },
            )
        },
        snackbarHost = { TaskySnackbarHost() },
    ) { padding ->
        Column(
            // consumeWindowInsets: the Scaffold padding already holds the navigation bar, which the
            // keyboard's inset includes too; without it the gap above the keyboard is too big.
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextLine(name, { name = it }, R.string.field_name, isError = name.isBlank() && loadedFor != null)
            TextLine(
                servings, { servings = it }, R.string.meals_default_servings, isError = servingsValue == null,
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                supporting = stringResource(R.string.meals_default_servings_help),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextLine(
                    prep, { prep = it }, R.string.editor_prep_minutes, Modifier.weight(1f), isError = prepValue.isFailure,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                )
                TextLine(
                    cook, { cook = it }, R.string.editor_cook_minutes, Modifier.weight(1f), isError = cookValue.isFailure,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextLine(
                    imageUrl, { imageUrl = it }, R.string.editor_image_url, Modifier.weight(1f),
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                )
                if (imageUrl.isNotBlank()) {
                    MealImage(imageUrl.trim(), name, Modifier.size(64.dp).clip(MaterialTheme.shapes.small), small = true)
                }
            }

            EditorLabel(R.string.filter_difficulty)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val options = listOf<RecipeDifficulty?>(null) + RecipeDifficulty.entries
                options.forEachIndexed { i, d ->
                    SegmentedButton(
                        selected = difficulty == d,
                        onClick = { difficulty = d },
                        shape = SegmentedButtonDefaults.itemShape(i, options.size),
                        label = { Text(d?.let { difficultyLabel(it) } ?: stringResource(R.string.editor_not_set)) },
                    )
                }
            }

            EditorLabel(R.string.filter_course)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val chosen = courses.map(::fold).toSet()
                val custom = courses.filter { c -> SUGGESTED_COURSES.none { fold(it) == fold(c) } }
                (SUGGESTED_COURSES + custom).forEach { c ->
                    FilterChip(
                        selected = fold(c) in chosen,
                        onClick = { courses = if (fold(c) in chosen) courses.filter { fold(it) != fold(c) } else courses + c },
                        label = { Text(c) },
                    )
                }
            }
            ChipInput(R.string.editor_other_course, onAdd = { c -> if (courses.none { fold(it) == fold(c) }) courses = courses + c })

            SuggestionField(cuisine, { cuisine = it }, R.string.filter_cuisine, s.cuisines)

            EditorLabel(R.string.filter_diet)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Diet.entries.forEach { d ->
                    FilterChip(selected = d in diets, onClick = { diets = if (d in diets) diets - d else diets + d }, label = { Text(dietLabel(d)) })
                }
            }

            EditorLabel(R.string.filter_tags)
            if (tags.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tags.forEach { t ->
                        InputChip(
                            selected = false,
                            onClick = { tags = tags - t },
                            label = { Text(t) },
                            trailingIcon = { Icon(Icons.Filled.Close, stringResource(R.string.filter_remove, t), Modifier.size(18.dp)) },
                        )
                    }
                }
            }
            ChipInput(
                R.string.editor_add_tag,
                suggestions = s.tags.filter { t -> tags.none { fold(it) == fold(t) } },
                onAdd = { t -> if (tags.none { fold(it) == fold(t) }) tags = tags + t },
            )

            TextLine(url, { url = it }, R.string.meals_url, keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
            TextLine(notes, { notes = it }, R.string.meals_notes, singleLine = false)

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.page_steps), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { pasting = true }) {
                    Icon(Icons.Filled.ContentPaste, null, Modifier.size(18.dp))
                    Text(stringResource(R.string.editor_paste_steps), Modifier.padding(start = 6.dp))
                }
            }
            val stepSections = Recipe.sections(steps.map { it.section })
            steps.forEachIndexed { i, step ->
                StepEditor(
                    index = i,
                    count = steps.size,
                    step = step,
                    headingShown = step.section != null || i.toString() in headingOpen,
                    sectionSuggestions = stepSections,
                    onChange = { new -> steps = steps.toMutableList().also { it[i] = new } },
                    onToggleHeading = {
                        if (step.section != null || i.toString() in headingOpen) {
                            headingOpen = headingOpen - i.toString()
                            steps = steps.toMutableList().also { it[i] = step.copy(section = null) }
                        } else {
                            headingOpen = headingOpen + i.toString()
                        }
                    },
                    onMove = { by ->
                        headingOpen = emptyList()
                        steps = Recipe.move(steps, i, i + by)
                    },
                    onDelete = {
                        headingOpen = emptyList()
                        steps = steps.filterIndexed { j, _ -> j != i }
                    },
                )
            }
            OutlinedButton(onClick = { steps = steps + RecipeStep("", steps.lastOrNull()?.section) }) {
                Icon(Icons.Filled.Add, null)
                Text(stringResource(R.string.editor_add_step))
            }

            Button(
                enabled = valid && dirty,
                onClick = { vm.save(input) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) { Text(stringResource(if (meal == null) R.string.meals_create else R.string.action_save)) }

            if (meal != null) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.meals_ingredients), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { ingredientDialog = IngredientDialog.New }) {
                        Icon(Icons.Filled.Add, null)
                        Text(stringResource(R.string.meals_add_ingredient))
                    }
                }
                if (s.ingredients.isEmpty()) {
                    Text(stringResource(R.string.meals_no_ingredients), style = MaterialTheme.typography.bodyMedium)
                }
                Recipe.groupBySection(s.ingredients) { it.row.section }.forEach { section ->
                    section.title?.let { Text(it, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
                    section.entries.forEach { ing ->
                        ListItem(
                            modifier = Modifier.clickable { ingredientDialog = IngredientDialog.Edit(ing.row, ing.itemName) },
                            headlineContent = { Text(ing.itemName) },
                            supportingContent = ing.row.note?.let { { Text(it) } },
                            trailingContent = { Text(Units.formatAmount(ing.row.amount, ing.row.unit)) },
                        )
                    }
                }
            }
        }
    }

    if (pasting) {
        PasteStepsDialog(onDismiss = { pasting = false }) { pasted ->
            val section = steps.lastOrNull()?.section
            // A trailing empty step (just added) is replaced rather than kept.
            val base = if (steps.lastOrNull()?.text?.isBlank() == true) steps.dropLast(1) else steps
            steps = base + pasted.map { RecipeStep(it, section) }
            pasting = false
        }
    }
    val sections = Recipe.sections(s.ingredients.map { it.row.section })
    when (val d = ingredientDialog) {
        null -> Unit
        IngredientDialog.New -> IngredientEditor(null, "", s.items, sections, onDismiss = { ingredientDialog = null }, onDelete = null) { n, a, u, note, sec ->
            vm.addIngredient(n, a, u, note, sec)
            ingredientDialog = null
        }
        is IngredientDialog.Edit -> IngredientEditor(
            d.row, d.itemName, s.items, sections,
            onDismiss = { ingredientDialog = null },
            onDelete = { vm.deleteIngredient(IngredientLine(d.row, d.itemName)); ingredientDialog = null },
        ) { n, a, u, note, sec ->
            vm.updateIngredient(d.row, n, a, u, note, sec)
            ingredientDialog = null
        }
    }
}

@Composable
internal fun EditorLabel(text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
}

/** A text field that turns what's typed into a chip on Enter (or the add button). */
@Composable
internal fun ChipInput(label: Int, suggestions: List<String> = emptyList(), onAdd: (String) -> Unit) {
    var text by rememberSaveable(label) { mutableStateOf("") }
    fun add() {
        Recipe.cleanList(text.split(',')).forEach(onAdd)
        text = ""
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (suggestions.isEmpty()) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }),
                modifier = Modifier.weight(1f),
            )
        } else {
            SuggestionField(text, { text = it }, label, suggestions, Modifier.weight(1f))
        }
        IconButton(onClick = ::add, enabled = text.isNotBlank()) { Icon(Icons.Filled.Add, stringResource(R.string.action_add)) }
    }
}

@Composable
internal fun StepEditor(
    index: Int,
    count: Int,
    step: RecipeStep,
    headingShown: Boolean,
    sectionSuggestions: List<String>,
    onChange: (RecipeStep) -> Unit,
    onToggleHeading: () -> Unit,
    onMove: (Int) -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (headingShown) {
                SuggestionField(
                    step.section.orEmpty(), { onChange(step.copy(section = it.take(200))) }, R.string.editor_step_section,
                    sectionSuggestions,
                )
            }
            OutlinedTextField(
                value = step.text,
                onValueChange = { onChange(step.copy(text = it.take(5000))) },
                label = { Text(stringResource(R.string.editor_step_n, index + 1)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = onToggleHeading) {
                    Icon(Icons.Filled.Title, stringResource(if (headingShown) R.string.editor_remove_heading else R.string.editor_add_heading))
                }
                IconButton(onClick = { onMove(-1) }, enabled = index > 0) {
                    Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.editor_move_up))
                }
                IconButton(onClick = { onMove(1) }, enabled = index < count - 1) {
                    Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.editor_move_down))
                }
                IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, stringResource(R.string.editor_delete_step)) }
            }
        }
    }
}

@Composable
private fun PasteStepsDialog(onDismiss: () -> Unit, onAdd: (List<String>) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val split = Recipe.splitPastedSteps(text)
    EntryDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.editor_paste_steps),
        confirmButton = {
            TextButton(enabled = split.isNotEmpty(), onClick = { onAdd(split) }) {
                Text(androidx.compose.ui.res.pluralStringResource(R.plurals.editor_add_n_steps, split.size, split.size))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) {
        Text(stringResource(R.string.editor_paste_help), style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(stringResource(R.string.page_steps)) },
            minLines = 5,
            modifier = Modifier.fillMaxWidth().widthIn(min = 240.dp),
        )
    }
}

@Composable
private fun IngredientEditor(
    row: MealIngredientRow?,
    itemName: String,
    items: List<ItemRow>,
    sections: List<String>,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (String, Double?, String?, String?, String?) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(itemName) }
    var amount by rememberSaveable { mutableStateOf(row?.amount?.let(Units::number).orEmpty()) }
    var unit by rememberSaveable { mutableStateOf(row?.unit.orEmpty()) }
    var note by rememberSaveable { mutableStateOf(row?.note.orEmpty()) }
    var section by rememberSaveable { mutableStateOf(row?.section.orEmpty()) }
    val amountError = amount.isNotBlank() && Units.parseAmount(amount) == null
    EntryDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (row == null) R.string.meals_add_ingredient else R.string.meals_edit_ingredient),
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && !amountError,
                onClick = {
                    onSave(
                        name.trim(), Units.parseAmount(amount), unit.trim().ifEmpty { null }, note.trim().ifEmpty { null },
                        section.trim().take(200).ifEmpty { null },
                    )
                },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            Row {
                if (onDelete != null) TextButton(onClick = onDelete) { Text(stringResource(R.string.action_delete)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    ) {
        ItemNameField(name, { name = it }, items, onPick = { item ->
            name = item.name
            if (unit.isBlank()) unit = item.defaultUnit.orEmpty()
        })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AmountField(amount, { amount = it }, Modifier.weight(1f), isError = amountError)
            UnitField(unit, { unit = it }, Modifier.weight(1f))
        }
        TextLine(note, { note = it }, R.string.field_note)
        SuggestionField(section, { section = it }, R.string.editor_ingredient_section, sections)
        Text(stringResource(R.string.meals_amount_help), style = MaterialTheme.typography.bodySmall)
    }
}
