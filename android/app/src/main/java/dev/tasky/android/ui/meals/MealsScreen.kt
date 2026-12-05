package dev.tasky.android.ui.meals

import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ListItem
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddShoppingCart
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tasky.android.R
import dev.tasky.android.domain.CookedFilter
import dev.tasky.android.domain.MealCatalog
import dev.tasky.android.domain.MealFilter
import dev.tasky.android.domain.MealSort
import dev.tasky.android.domain.fold
import dev.tasky.android.ui.TaskySnackbarHost
import dev.tasky.android.ui.components.AdjustResizeForIme
import dev.tasky.android.ui.components.ItemNameField
import dev.tasky.android.ui.components.TaskyTopAppBar
import dev.tasky.android.ui.plan.AddToListDialog
import kotlinx.coroutines.launch
import dev.tasky.api.Diet
import dev.tasky.api.RecipeDifficulty

/** The two ways to add a meal. */
enum class NewMeal { Import, Write }

/**
 * The Meals tab: a photo catalog with search, filters and sort.
 * [onNewMeal] is the single entry point for adding a meal: the button asks whether to import a
 * recipe from a link or write one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MealsScreen(vm: MealsViewModel, onOpen: (String) -> Unit, onNewMeal: (NewMeal) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    if (choosing) {
        ModalBottomSheet(onDismissRequest = { choosing = false }) {
            ListItem(
                modifier = Modifier.clickable { choosing = false; onNewMeal(NewMeal.Import) },
                leadingContent = { Icon(Icons.Filled.Link, null) },
                headlineContent = { Text(stringResource(R.string.new_meal_import)) },
                supportingContent = { Text(stringResource(R.string.new_meal_import_help)) },
            )
            ListItem(
                modifier = Modifier.clickable { choosing = false; onNewMeal(NewMeal.Write) }
                    .then(if (vm.canRedeem) Modifier else Modifier.padding(bottom = 16.dp)),
                leadingContent = { Icon(Icons.Filled.Edit, null) },
                headlineContent = { Text(stringResource(R.string.new_meal_write)) },
                supportingContent = { Text(stringResource(R.string.new_meal_write_help)) },
            )
            if (vm.canRedeem) {
                ListItem(
                    modifier = Modifier.clickable { choosing = false; vm.startRedeem() }.padding(bottom = 16.dp),
                    leadingContent = { Icon(Icons.Filled.Share, null) },
                    headlineContent = { Text(stringResource(R.string.new_meal_shared)) },
                    supportingContent = { Text(stringResource(R.string.new_meal_shared_help)) },
                )
            }
        }
    }
    val redeem by vm.redeem.collectAsState()
    redeem?.let { r -> RedeemShareDialog(r, onRedeem = { code -> vm.redeem(code, onOpen) }, onDismiss = vm::dismissRedeem) }
    val s by vm.state.collectAsState()
    var filtersOpen by rememberSaveable { mutableStateOf(false) }
    var sortOpen by remember { mutableStateOf(false) }
    // The add-to-list checklist for one meal, opened from its card (#17).
    var adding by remember { mutableStateOf<AddToListContent?>(null) }
    val scope = rememberCoroutineScope()
    Scaffold(
        topBar = {
            TaskyTopAppBar(
                title = { Text(stringResource(R.string.meals_title)) },
                actions = {
                    Box {
                        IconButton(onClick = { sortOpen = true }) {
                            Icon(Icons.AutoMirrored.Filled.Sort, stringResource(R.string.catalog_sort))
                        }
                        DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                            MealSort.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(sortLabel(option)) },
                                    leadingIcon = { if (option == s.sort) Icon(Icons.Filled.Check, null) else Box(Modifier.size(24.dp)) },
                                    onClick = { vm.setSort(option); sortOpen = false },
                                )
                            }
                        }
                    }
                },
            )
        },
        snackbarHost = { TaskySnackbarHost() },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { choosing = true },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text(stringResource(R.string.meals_new)) },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            val cards = s.cards
            if (cards != null && s.total == 0) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.meals_empty), style = MaterialTheme.typography.bodyLarge)
                }
                return@Column
            }
            SearchRow(s.filter, onQuery = vm::setQuery, onOpenFilters = { filtersOpen = true })
            ActiveFilterChips(s, vm)
            if (cards != null && cards.isEmpty()) {
                Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(stringResource(R.string.catalog_no_match), style = MaterialTheme.typography.bodyLarge)
                    TextButton(onClick = { vm.clearFilters(); vm.setQuery("") }) { Text(stringResource(R.string.catalog_clear_all)) }
                }
            } else {
                LazyVerticalGrid(
                    // Two columns on phones, more on wider screens.
                    columns = GridCells.Adaptive(minSize = 160.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(cards.orEmpty(), key = { it.meal.id }) { card ->
                        MealCardView(
                            card,
                            onClick = { onOpen(card.meal.id) },
                            onAddToList = { scope.launch { adding = vm.addToListDialog(card.meal) } },
                        )
                    }
                }
            }
        }
    }

    if (filtersOpen) {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { filtersOpen = false }, sheetState = sheet) {
            FilterSheet(s, vm, onDone = { filtersOpen = false })
        }
    }

    adding?.let { d ->
        AddToListDialog(
            title = d.mealName,
            lists = d.lists,
            rows = d.rows,
            headerPerMeal = false,
            onAdd = vm::addToList,
            onDismiss = { adding = null },
        )
    }
}

@Composable
private fun sortLabel(sort: MealSort): String = stringResource(
    when (sort) {
        MealSort.Name -> R.string.sort_name
        MealSort.RecentlyAdded -> R.string.sort_recently_added
        MealSort.LastCooked -> R.string.sort_last_cooked
        MealSort.Quickest -> R.string.sort_quickest
    },
)

@Composable
private fun SearchRow(filter: MealFilter, onQuery: (String) -> Unit, onOpenFilters: () -> Unit) {
    val focus = LocalFocusManager.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = filter.query,
            onValueChange = onQuery,
            placeholder = { Text(stringResource(R.string.catalog_search)) },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = if (filter.query.isNotEmpty()) {
                { IconButton(onClick = { onQuery("") }) { Icon(Icons.Filled.Close, stringResource(R.string.catalog_clear_search)) } }
            } else {
                null
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            modifier = Modifier.weight(1f),
        )
        val count = filter.activeCount
        IconButton(onClick = onOpenFilters, modifier = Modifier.padding(start = 4.dp)) {
            BadgedBox(badge = { if (count > 0) Badge { Text(count.toString()) } }) {
                Icon(
                    Icons.Filled.FilterList,
                    if (count > 0) pluralStringResource(R.plurals.catalog_filters_active, count, count) else stringResource(R.string.catalog_filters),
                )
            }
        }
    }
}

/** One removable chip per active filter, and "Clear all". */
@Composable
private fun ActiveFilterChips(s: CatalogState, vm: MealsViewModel) {
    val f = s.filter
    if (f.activeCount == 0) return
    data class Chip(val key: String, val label: String, val remove: (MealFilter) -> MealFilter)
    val chips = buildList {
        f.includeItems.forEach { id ->
            add(Chip("in$id", stringResource(R.string.filter_chip_with, s.itemNames[id] ?: "?")) { it.copy(includeItems = it.includeItems - id) })
        }
        f.excludeItems.forEach { id ->
            add(Chip("ex$id", stringResource(R.string.filter_chip_without, s.itemNames[id] ?: "?")) { it.copy(excludeItems = it.excludeItems - id) })
        }
        f.maxMinutes?.let { add(Chip("time", stringResource(R.string.filter_max_minutes, it)) { f2 -> f2.copy(maxMinutes = null) }) }
        f.difficulties.forEach { d -> add(Chip("d$d", difficultyLabel(d)) { it.copy(difficulties = it.difficulties - d) }) }
        f.courses.forEach { c -> add(Chip("c$c", c) { it.copy(courses = it.courses - c) }) }
        f.cuisines.forEach { c -> add(Chip("q$c", c) { it.copy(cuisines = it.cuisines - c) }) }
        f.diets.forEach { d -> add(Chip("diet$d", dietLabel(d)) { it.copy(diets = it.diets - d) }) }
        f.tags.forEach { t -> add(Chip("t$t", "#$t") { it.copy(tags = it.tags - t) }) }
        f.cooked?.let { add(Chip("cooked", cookedLabel(it)) { f2 -> f2.copy(cooked = null) }) }
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(chips, key = { it.key }) { chip ->
            InputChip(
                selected = true,
                onClick = { vm.update(chip.remove) },
                label = { Text(chip.label) },
                trailingIcon = { Icon(Icons.Filled.Close, stringResource(R.string.filter_remove, chip.label), Modifier.size(18.dp)) },
            )
        }
        item(key = "clear") { TextButton(onClick = vm::clearFilters) { Text(stringResource(R.string.catalog_clear_all)) } }
    }
}

@Composable
private fun cookedLabel(c: CookedFilter): String = when (c) {
    CookedFilter.Never -> stringResource(R.string.filter_never_cooked)
    is CookedFilter.NotInWeeks -> pluralStringResource(R.plurals.filter_not_cooked_weeks, c.weeks, c.weeks)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MealCardView(card: MealCard, onClick: () -> Unit, onAddToList: () -> Unit) {
    val f = card.facts
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Box {
            MealImage(card.meal.imageUrl, card.meal.name, Modifier.fillMaxWidth().aspectRatio(4f / 3f))
            // Only meals with ingredients have anything to put on a list.
            if (f.ingredientItemIds.isNotEmpty()) {
                FilledTonalIconButton(onClick = onAddToList, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                    Icon(Icons.Filled.AddShoppingCart, stringResource(R.string.plan_add_to_list))
                }
            }
        }
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(card.meal.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val details = listOfNotNull(f.totalMinutes?.let { minutesLabel(it) }, f.difficulty?.let { difficultyLabel(it) })
            if (details.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                    if (f.totalMinutes != null) Icon(Icons.Filled.Timer, null, Modifier.size(14.dp).padding(end = 2.dp))
                    Text(
                        details.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalContentColor.current.copy(alpha = 0.72f),
                    )
                }
            }
            if (f.diets.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
                    f.diets.forEach { DietBadge(it) }
                }
            }
        }
    }
}

@Composable
internal fun DietBadge(d: Diet) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
        Text(dietLabel(d), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilterSheet(s: CatalogState, vm: MealsViewModel, onDone: () -> Unit) {
    val f = s.filter
    // Pads for the keyboard itself (see Ime.kt); switching to adjustResize lets the ingredient menus open above it.
    AdjustResizeForIme()
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.catalog_filters), style = MaterialTheme.typography.titleLarge)

        FilterGroup(R.string.filter_ingredients)
        IngredientPicker(s, R.string.filter_contains, f.includeItems) { id -> vm.update { it.copy(includeItems = it.includeItems + id, excludeItems = it.excludeItems - id) } }
        ChipRow(f.includeItems.map { it to stringResource(R.string.filter_chip_with, s.itemNames[it] ?: "?") }) { id ->
            vm.update { it.copy(includeItems = it.includeItems - id) }
        }
        IngredientPicker(s, R.string.filter_without, f.excludeItems) { id -> vm.update { it.copy(excludeItems = it.excludeItems + id, includeItems = it.includeItems - id) } }
        ChipRow(f.excludeItems.map { it to stringResource(R.string.filter_chip_without, s.itemNames[it] ?: "?") }) { id ->
            vm.update { it.copy(excludeItems = it.excludeItems - id) }
        }

        FilterGroup(R.string.filter_total_time)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MealCatalog.TIME_LIMITS.forEach { limit ->
                FilterChip(
                    selected = f.maxMinutes == limit,
                    onClick = { vm.update { it.copy(maxMinutes = if (it.maxMinutes == limit) null else limit) } },
                    label = { Text(stringResource(R.string.filter_max_minutes, limit)) },
                )
            }
        }

        FilterGroup(R.string.filter_difficulty)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RecipeDifficulty.entries.forEach { d ->
                FilterChip(
                    selected = d in f.difficulties,
                    onClick = { vm.update { it.copy(difficulties = it.difficulties.toggle(d)) } },
                    label = { Text(difficultyLabel(d)) },
                )
            }
        }

        FacetGroup(R.string.filter_course, s.facets.courses, f.courses) { c -> vm.update { it.copy(courses = it.courses.toggleFolded(c)) } }
        FacetGroup(R.string.filter_cuisine, s.facets.cuisines, f.cuisines) { c -> vm.update { it.copy(cuisines = it.cuisines.toggleFolded(c)) } }

        FilterGroup(R.string.filter_diet)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Diet.entries.forEach { d ->
                FilterChip(
                    selected = d in f.diets,
                    onClick = { vm.update { it.copy(diets = it.diets.toggle(d)) } },
                    label = { Text(dietLabel(d)) },
                )
            }
        }

        FacetGroup(R.string.filter_tags, s.facets.tags, f.tags) { t -> vm.update { it.copy(tags = it.tags.toggleFolded(t)) } }

        FilterGroup(R.string.filter_history)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val options = MealCatalog.WEEK_OPTIONS.map { CookedFilter.NotInWeeks(it) } + CookedFilter.Never
            options.forEach { c ->
                FilterChip(
                    selected = f.cooked == c,
                    onClick = { vm.update { it.copy(cooked = if (it.cooked == c) null else c) } },
                    label = { Text(cookedLabel(c)) },
                )
            }
        }

        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = vm::clearFilters, enabled = f.activeCount > 0, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.catalog_clear_all))
            }
            val n = s.cards?.size ?: 0
            Button(onClick = onDone, modifier = Modifier.weight(1f)) { Text(pluralStringResource(R.plurals.catalog_show_n, n, n)) }
        }
    }
}

@Composable
private fun FilterGroup(title: Int) {
    Text(stringResource(title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
}

/** Chips for values present in the catalog; hidden when there are none. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FacetGroup(title: Int, values: List<String>, selected: Set<String>, onToggle: (String) -> Unit) {
    if (values.isEmpty()) return
    val chosen = selected.map(::fold).toSet()
    FilterGroup(title)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        values.forEach { v -> FilterChip(selected = fold(v) in chosen, onClick = { onToggle(v) }, label = { Text(v) }) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipRow(chips: List<Pair<String, String>>, onRemove: (String) -> Unit) {
    if (chips.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        chips.forEach { (id, label) ->
            InputChip(
                selected = true,
                onClick = { onRemove(id) },
                label = { Text(label) },
                trailingIcon = { Icon(Icons.Filled.Close, stringResource(R.string.filter_remove, label), Modifier.size(18.dp)) },
            )
        }
    }
}

/** Autocomplete over items used in some meal; picking one adds it and clears the field. */
@Composable
private fun IngredientPicker(s: CatalogState, label: Int, already: Set<String>, onPick: (String) -> Unit) {
    var text by rememberSaveable(label) { mutableStateOf("") }
    ItemNameField(
        value = text,
        onValueChange = { text = it },
        items = s.ingredientItems.filter { it.id !in already },
        onPick = { item ->
            onPick(item.id)
            text = ""
        },
        label = label,
    )
}

private fun <T> Set<T>.toggle(v: T): Set<T> = if (v in this) this - v else this + v

/** Toggles a free-text facet value, matching folded (so "Main" and "main" are one chip). */
private fun Set<String>.toggleFolded(v: String): Set<String> {
    val key = fold(v)
    return if (any { fold(it) == key }) filterTo(mutableSetOf()) { fold(it) != key } else this + v
}
