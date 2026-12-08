package dev.tasky.android.ui.meals

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.core.content.FileProvider
import dev.tasky.android.ui.LocalSnackbarHostState
import dev.tasky.android.ui.errorMessage
import java.io.File
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddShoppingCart
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestaurantMenu
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tasky.android.R
import dev.tasky.android.data.db.courseList
import dev.tasky.android.data.db.dietList
import dev.tasky.android.data.db.recipeDifficulty
import dev.tasky.android.data.db.stepList
import dev.tasky.android.data.db.tagList
import dev.tasky.android.domain.Recipe
import dev.tasky.android.domain.Units
import dev.tasky.android.ui.TaskySnackbarHost
import dev.tasky.android.ui.components.TaskyTopAppBar
import dev.tasky.android.ui.plan.AddToListDialog
import dev.tasky.android.ui.plan.EntryEditor
import dev.tasky.android.ui.plan.ProposalRow
import dev.tasky.api.MealSlot
import kotlinx.coroutines.launch
import java.time.LocalDate

private sealed interface PageDialog {
    data object Plan : PageDialog
    data class AddToList(val rows: List<ProposalRow>) : PageDialog
}

/**
 * A meal's page: photo, facts, ingredients scaled to the chosen servings, steps and notes.
 * [onCook] opens cooking mode at the chosen servings; the button shows when the meal has steps.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MealPageScreen(vm: MealPageViewModel, onBack: () -> Unit, onEdit: () -> Unit, onCook: ((servings: Int) -> Unit)? = null) {
    val s by vm.state.collectAsState()
    var dialog by remember { mutableStateOf<PageDialog?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(s.gone) { if (s.gone) onBack() }
    val meal = s.meal
    val share by vm.share.collectAsState()
    share?.let { if (meal != null) ShareMealDialog(meal.name, it, vm::dismissShare) }
    val pdf by vm.pdf.collectAsState()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbar = LocalSnackbarHostState.current
    LaunchedEffect(pdf) {
        when (val p = pdf) {
            is PdfExport.Ready -> {
                runCatching { sharePdf(context, meal?.name.orEmpty(), p.bytes) }
                    .onFailure { snackbar.showSnackbar(resources.getString(R.string.meal_pdf_failed, it.message.orEmpty())) }
                vm.pdfHandled()
            }
            is PdfExport.Failed -> {
                vm.pdfHandled()
                snackbar.showSnackbar(resources.getString(R.string.meal_pdf_failed, resources.errorMessage(p.error)))
            }
            else -> Unit
        }
    }

    Scaffold(
        topBar = {
            TaskyTopAppBar(
                title = { Text(meal?.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                },
                actions = {
                    if (meal != null) {
                        if (vm.canShare) {
                            IconButton(onClick = vm::share) { Icon(Icons.Filled.Share, stringResource(R.string.meal_share)) }
                            IconButton(onClick = { vm.exportPdf(s.servings) }, enabled = pdf == null) {
                                if (pdf == PdfExport.Loading) {
                                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Filled.PictureAsPdf, stringResource(R.string.meal_pdf))
                                }
                            }
                        }
                        IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, stringResource(R.string.meals_edit)) }
                        IconButton(onClick = vm::delete) { Icon(Icons.Filled.Delete, stringResource(R.string.meals_delete)) }
                    }
                },
            )
        },
        snackbarHost = { TaskySnackbarHost() },
    ) { padding ->
        if (meal == null) return@Scaffold
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState())) {
                MealImage(meal.imageUrl, meal.name, Modifier.fillMaxWidth().aspectRatio(16f / 10f))
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(meal.name, style = MaterialTheme.typography.headlineSmall)

                    val times = buildList {
                        meal.prepMinutes?.let { add(stringResource(R.string.page_prep, minutesLabel(it))) }
                        meal.cookMinutes?.let { add(stringResource(R.string.page_cook, minutesLabel(it))) }
                        if (meal.prepMinutes != null && meal.cookMinutes != null) {
                            add(stringResource(R.string.page_total, minutesLabel(meal.prepMinutes + meal.cookMinutes)))
                        }
                    }
                    if (times.isNotEmpty()) {
                        Text(times.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = LocalContentColor.current.copy(alpha = 0.8f))
                    }

                    val difficulty = meal.recipeDifficulty
                    val labels = meal.courseList + listOfNotNull(meal.cuisine)
                    if (difficulty != null || labels.isNotEmpty() || meal.dietList.isNotEmpty() || meal.tagList.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            difficulty?.let { Tag(difficultyLabel(it), strong = true) }
                            labels.forEach { Tag(it) }
                            meal.dietList.forEach { DietBadge(it) }
                            meal.tagList.forEach { Tag("#$it") }
                        }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (onCook != null && meal.stepList.isNotEmpty()) {
                            Button(onClick = { onCook(s.servings) }) {
                                Icon(Icons.Filled.RestaurantMenu, null, Modifier.size(18.dp))
                                Text(stringResource(R.string.page_cook_action), Modifier.padding(start = 8.dp))
                            }
                        }
                        FilledTonalButton(onClick = { dialog = PageDialog.Plan }) {
                            Icon(Icons.Filled.CalendarMonth, null, Modifier.size(18.dp))
                            Text(stringResource(R.string.page_plan), Modifier.padding(start = 8.dp))
                        }
                        FilledTonalButton(
                            enabled = s.ingredients.isNotEmpty(),
                            onClick = { scope.launch { dialog = PageDialog.AddToList(vm.proposals()) } },
                        ) {
                            Icon(Icons.Filled.AddShoppingCart, null, Modifier.size(18.dp))
                            Text(stringResource(R.string.plan_add_to_list), Modifier.padding(start = 8.dp))
                        }
                    }

                    HorizontalDivider()
                    ServingsStepper(s.servings, meal.defaultServings, vm::setServings)

                    SectionTitle(R.string.meals_ingredients)
                    if (s.ingredients.isEmpty()) {
                        Text(stringResource(R.string.meals_no_ingredients), style = MaterialTheme.typography.bodyMedium)
                    }
                    s.sections.forEach { section ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            section.title?.let { Text(it, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
                            section.entries.forEach { line ->
                                Row(Modifier.fillMaxWidth()) {
                                    Text(
                                        Units.formatAmount(line.amount, line.unit),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.widthIn(min = 88.dp).padding(end = 12.dp),
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(line.itemName, style = MaterialTheme.typography.bodyLarge)
                                        line.row.note?.let {
                                            Text(it, style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = 0.72f))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val steps = meal.stepList
                    if (steps.isNotEmpty()) {
                        HorizontalDivider()
                        SectionTitle(R.string.page_steps)
                        Recipe.groupSteps(steps).forEach { section ->
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                section.title?.let { Text(it, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
                                section.entries.forEach { step ->
                                    Row {
                                        Text(
                                            "${step.number}.",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.widthIn(min = 32.dp),
                                        )
                                        Text(step.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }

                    meal.notes?.let { notes ->
                        HorizontalDivider()
                        SectionTitle(R.string.meals_notes)
                        Text(notes, style = MaterialTheme.typography.bodyLarge)
                    }

                    meal.url?.let { url ->
                        val uri = LocalUriHandler.current
                        TextButton(onClick = { runCatching { uri.openUri(url) } }) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp))
                            Text(stringResource(R.string.page_source, hostOf(url)), Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        }
    }

    when (val d = dialog) {
        null -> Unit
        PageDialog.Plan -> if (meal != null) {
            val today = LocalDate.now()
            EntryEditor(
                meals = s.meals,
                members = s.members,
                days = (0L until 14L).map { today.plusDays(it) },
                date = today,
                slot = MealSlot.Dinner,
                entry = null,
                initialMealId = meal.id,
                onDismiss = { dialog = null },
            ) { _, input ->
                vm.plan(input)
                dialog = null
            }
        }
        is PageDialog.AddToList -> AddToListDialog(
            title = stringResource(R.string.plan_add_to_list),
            lists = s.lists,
            rows = d.rows,
            headerPerMeal = false,
            onAdd = vm::addToList,
            onDismiss = { dialog = null },
        )
    }
}

@Composable
private fun SectionTitle(text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Tag(text: String, strong: Boolean = false) {
    Surface(
        color = if (strong) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    }
}

@Composable
private fun ServingsStepper(servings: Int, recipeServings: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.meals_default_servings), style = MaterialTheme.typography.titleMedium)
            if (servings != recipeServings) {
                Text(
                    stringResource(R.string.page_recipe_for, servingsLabel(recipeServings)),
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalContentColor.current.copy(alpha = 0.72f),
                )
            }
        }
        OutlinedIconButton(onClick = { onChange(servings - 1) }, enabled = servings > 1) {
            Icon(Icons.Filled.Remove, stringResource(R.string.page_fewer_servings))
        }
        val label = servingsLabel(servings)
        Text(
            servings.toString(),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 16.dp).semantics { contentDescription = label },
        )
        OutlinedIconButton(onClick = { onChange(servings + 1) }, enabled = servings < 1000) {
            Icon(Icons.Filled.Add, stringResource(R.string.page_more_servings))
        }
    }
}

/** `www.example.com/recipes/1` → `example.com`. */
internal fun hostOf(url: String): String =
    runCatching { java.net.URI(url.trim()).host }.getOrNull()?.removePrefix("www.") ?: url

/** Writes the PDF to the cache (shared through the app's FileProvider) and opens the share sheet. */
private fun sharePdf(context: Context, mealName: String, bytes: ByteArray) {
    val dir = File(context.cacheDir, "recipes").apply { mkdirs() }
    dir.listFiles()?.forEach { it.delete() }
    val safe = mealName.trim().replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").take(80).ifBlank { "Recipe" }
    val file = File(dir, "$safe.pdf").apply { writeBytes(bytes) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/pdf")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_TITLE, mealName)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri(mealName, uri) }
    context.startActivity(Intent.createChooser(send, mealName))
}
