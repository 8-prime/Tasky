package dev.tasky.android.ui.meals

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.tasky.android.R
import dev.tasky.android.data.db.MealRow
import dev.tasky.android.domain.Recipe
import dev.tasky.android.domain.RecipeImport
import dev.tasky.android.domain.SUGGESTED_COURSES
import dev.tasky.android.domain.fold
import dev.tasky.android.ui.TaskySnackbarHost
import dev.tasky.android.ui.components.AmountField
import dev.tasky.android.ui.components.ItemNameField
import dev.tasky.android.ui.components.SuggestionField
import dev.tasky.android.ui.components.TaskyTopAppBar
import dev.tasky.android.ui.components.TextLine
import dev.tasky.android.ui.components.UnitField
import dev.tasky.api.Diet
import dev.tasky.api.RecipeStep

/**
 * Import from URL: a link field (prefilled from the clipboard), then a review of the parsed
 * recipe. Nothing is saved before the user taps "Create meal"; then [onOpenMeal] opens it.
 */
@Composable
fun RecipeImportScreen(vm: RecipeImportViewModel, onClose: () -> Unit, onOpenMeal: (String) -> Unit) {
    val s by vm.state.collectAsState()
    LaunchedEffect(s.savedMealId) { s.savedMealId?.let(onOpenMeal) }
    val review = s.review
    if (review == null) {
        UrlStep(s, vm, onClose)
    } else {
        BackHandler(onBack = vm::backToUrl)
        ReviewStep(s, review, vm)
    }
    if (s.duplicates.isNotEmpty()) {
        DuplicateDialog(
            s.duplicates.first(),
            onOpen = { meal -> vm.dismissDuplicates(); onOpenMeal(meal.id) },
            onImport = vm::importAnyway,
            onDismiss = vm::dismissDuplicates,
        )
    }
}

@Composable
private fun UrlStep(s: RecipeImportState, vm: RecipeImportViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    var prefilled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!prefilled && s.url.isBlank()) clipboardUrl(context)?.let(vm::setUrl)
        prefilled = true
    }
    Scaffold(
        topBar = {
            TaskyTopAppBar(
                title = { Text(stringResource(R.string.import_title)) },
                navigationIcon = {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                },
            )
        },
        snackbarHost = { TaskySnackbarHost() },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.import_help), style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                value = s.url,
                onValueChange = vm::setUrl,
                label = { Text(stringResource(R.string.import_url)) },
                singleLine = true,
                enabled = !s.loading,
                isError = s.failure != null,
                supportingText = s.failure?.let { { Text(failureMessage(it)) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onGo = { vm.parse() }),
                modifier = Modifier.fillMaxWidth().testTag("import_url"),
            )
            if (s.loading) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Text(stringResource(R.string.import_loading))
                }
            } else {
                Button(onClick = vm::parse, enabled = s.url.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.import_action))
                }
            }
        }
    }
}

/** A link on the clipboard, if there is one (reading it shows Android's "pasted" notice). */
private fun clipboardUrl(context: Context): String? = runCatching {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    RecipeImport.firstUrl(clip.getItemAt(0).text?.toString())
}.getOrNull()

@Composable
internal fun failureMessage(f: RecipeImport.Failure): String = stringResource(
    when (f) {
        RecipeImport.Failure.InvalidUrl -> R.string.import_error_invalid_url
        RecipeImport.Failure.BlockedAddress -> R.string.import_error_blocked_address
        RecipeImport.Failure.FetchFailed -> R.string.import_error_fetch_failed
        RecipeImport.Failure.TooLarge -> R.string.import_error_too_large
        RecipeImport.Failure.NotHtml -> R.string.import_error_not_html
        RecipeImport.Failure.Offline -> R.string.import_error_offline
        RecipeImport.Failure.Unsupported -> R.string.import_error_unsupported
        RecipeImport.Failure.AppOutdated -> R.string.banner_app_outdated
        RecipeImport.Failure.Other -> R.string.import_error_other
    },
)

@Composable
private fun DuplicateDialog(meal: MealRow, onOpen: (MealRow) -> Unit, onImport: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.import_duplicate_title)) },
        text = { Text(stringResource(R.string.import_duplicate_text, meal.name)) },
        confirmButton = { TextButton(onClick = { onOpen(meal) }) { Text(stringResource(R.string.import_open_existing)) } },
        dismissButton = { TextButton(onClick = onImport) { Text(stringResource(R.string.import_anyway)) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewStep(s: RecipeImportState, review: ImportReview, vm: RecipeImportViewModel) {
    val f = review.form
    val prepValue = Recipe.parseMinutes(f.prep)
    val cookValue = Recipe.parseMinutes(f.cook)
    Scaffold(
        topBar = {
            TaskyTopAppBar(
                title = { Text(stringResource(R.string.import_review_title)) },
                navigationIcon = {
                    IconButton(onClick = vm::backToUrl) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                },
            )
        },
        snackbarHost = { TaskySnackbarHost() },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!review.recipeFound) {
                Notice(stringResource(R.string.import_no_recipe))
            }
            if (f.imageUrl.isNotBlank()) {
                MealImage(f.imageUrl.trim(), f.name, Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium))
            }
            TextLine(f.name, { v -> vm.updateForm { it.copy(name = v.take(200)) } }, R.string.field_name, isError = f.name.isBlank())
            TextLine(
                f.servings, { v -> vm.updateForm { it.copy(servings = v) } }, R.string.meals_default_servings,
                isError = f.servingsValue == null,
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextLine(
                    f.prep, { v -> vm.updateForm { it.copy(prep = v) } }, R.string.editor_prep_minutes, Modifier.weight(1f),
                    isError = prepValue.isFailure, keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                )
                TextLine(
                    f.cook, { v -> vm.updateForm { it.copy(cook = v) } }, R.string.editor_cook_minutes, Modifier.weight(1f),
                    isError = cookValue.isFailure, keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                )
            }
            TextLine(
                f.imageUrl, { v -> vm.updateForm { it.copy(imageUrl = v) } }, R.string.editor_image_url,
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            )

            EditorLabel(R.string.filter_course)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val chosen = f.course.map(::fold).toSet()
                val custom = f.course.filter { c -> SUGGESTED_COURSES.none { fold(it) == fold(c) } }
                (SUGGESTED_COURSES + custom).forEach { c ->
                    FilterChip(
                        selected = fold(c) in chosen,
                        onClick = {
                            vm.updateForm { form ->
                                form.copy(course = if (fold(c) in chosen) form.course.filter { fold(it) != fold(c) } else form.course + c)
                            }
                        },
                        label = { Text(c) },
                    )
                }
            }
            ChipInput(R.string.editor_other_course, onAdd = { c ->
                vm.updateForm { form -> if (form.course.any { fold(it) == fold(c) }) form else form.copy(course = form.course + c) }
            })
            SuggestionField(f.cuisine, { v -> vm.updateForm { it.copy(cuisine = v) } }, R.string.filter_cuisine, s.cuisines)

            EditorLabel(R.string.filter_diet)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Diet.entries.forEach { d ->
                    FilterChip(
                        selected = d in f.diets,
                        onClick = { vm.updateForm { it.copy(diets = if (d in it.diets) it.diets - d else it.diets + d) } },
                        label = { Text(dietLabel(d)) },
                    )
                }
            }

            EditorLabel(R.string.filter_tags)
            if (f.tags.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    f.tags.forEach { t ->
                        InputChip(
                            selected = false,
                            onClick = { vm.updateForm { it.copy(tags = it.tags - t) } },
                            label = { Text(t) },
                            trailingIcon = { Icon(Icons.Filled.Close, stringResource(R.string.filter_remove, t), Modifier.size(18.dp)) },
                        )
                    }
                }
            }
            ChipInput(
                R.string.editor_add_tag,
                suggestions = s.tags.filter { t -> f.tags.none { fold(it) == fold(t) } },
                onAdd = { t -> vm.updateForm { form -> if (form.tags.any { fold(it) == fold(t) }) form else form.copy(tags = form.tags + t) } },
            )
            Text(stringResource(R.string.import_source, f.sourceUrl), style = MaterialTheme.typography.bodySmall)

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(stringResource(R.string.meals_ingredients), style = MaterialTheme.typography.titleMedium)
            if (review.lines.isEmpty()) {
                Text(stringResource(R.string.import_no_ingredients), style = MaterialTheme.typography.bodyMedium)
            }
            var lastSection: String? = null
            review.lines.forEachIndexed { i, line ->
                if (line.section != null && line.section != lastSection) {
                    Text(line.section, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                }
                lastSection = line.section
                IngredientLineEditor(line, s.matches.getOrNull(i), s, onChange = { change -> vm.updateLine(i, change) }, onRemove = { vm.removeLine(i) })
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(stringResource(R.string.page_steps), style = MaterialTheme.typography.titleMedium)
            val stepSections = Recipe.sections(f.steps.map { it.section })
            f.steps.forEachIndexed { i, step ->
                StepEditor(
                    index = i,
                    count = f.steps.size,
                    step = step,
                    headingShown = step.section != null,
                    sectionSuggestions = stepSections,
                    onChange = { new -> vm.updateForm { it.copy(steps = it.steps.toMutableList().also { l -> l[i] = new }) } },
                    onToggleHeading = {
                        vm.updateForm {
                            val cur = it.steps[i]
                            it.copy(steps = it.steps.toMutableList().also { l -> l[i] = cur.copy(section = if (cur.section == null) "" else null) })
                        }
                    },
                    onMove = { by -> vm.updateForm { it.copy(steps = Recipe.move(it.steps, i, i + by)) } },
                    onDelete = { vm.updateForm { it.copy(steps = it.steps.filterIndexed { j, _ -> j != i }) } },
                )
            }
            OutlinedButton(onClick = { vm.updateForm { it.copy(steps = it.steps + RecipeStep("", it.steps.lastOrNull()?.section)) } }) {
                Icon(Icons.Filled.Add, null)
                Text(stringResource(R.string.editor_add_step))
            }

            Button(
                enabled = vm.canSave && !s.saving,
                onClick = vm::save,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("import_save"),
            ) { Text(stringResource(R.string.meals_create)) }
        }
    }
}

@Composable
private fun Notice(text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun IngredientLineEditor(
    line: RecipeImport.Line,
    match: RecipeImport.Match?,
    s: RecipeImportState,
    onChange: ((RecipeImport.Line) -> RecipeImport.Line) -> Unit,
    onRemove: () -> Unit,
) {
    val colors = if (line.unparsed) {
        CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    } else {
        CardDefaults.cardColors()
    }
    Card(colors = colors, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (line.unparsed) {
                    Icon(Icons.Filled.Warning, stringResource(R.string.import_line_unparsed), Modifier.size(18.dp).padding(end = 4.dp))
                }
                Text(line.raw, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                IconButton(onClick = onRemove) { Icon(Icons.Filled.Delete, stringResource(R.string.import_remove_line)) }
            }
            if (line.unparsed) {
                Text(stringResource(R.string.import_line_unparsed), style = MaterialTheme.typography.labelMedium)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AmountField(line.amount, { v -> onChange { it.copy(amount = v) } }, Modifier.weight(1f), isError = !line.amountValid)
                UnitField(line.unit, { v -> onChange { it.copy(unit = v.take(32)) } }, Modifier.weight(1f))
            }
            ItemNameField(
                line.name, { v -> onChange { it.copy(name = v.take(200)) } }, s.items,
                onPick = { item -> onChange { it.copy(name = item.name) } },
                modifier = Modifier.fillMaxWidth(),
                isError = line.name.isBlank(),
            )
            line.note?.let { Text(stringResource(R.string.import_note, it), style = MaterialTheme.typography.bodySmall) }
            MatchLabel(match)
        }
    }
}

@Composable
private fun MatchLabel(match: RecipeImport.Match?) {
    val text = when (match) {
        null -> return
        is RecipeImport.Match.Existing -> stringResource(R.string.import_match_existing, match.item.name)
        is RecipeImport.Match.New -> stringResource(R.string.import_match_new, match.category?.name ?: stringResource(R.string.list_uncategorized))
    }
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = if (match is RecipeImport.Match.Existing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
