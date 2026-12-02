package dev.tasky.android.ui.cooking

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.tasky.android.R
import dev.tasky.android.cooking.CookingTimers
import dev.tasky.android.domain.KitchenTimer
import dev.tasky.android.domain.KitchenTimers
import dev.tasky.android.domain.StepDuration
import dev.tasky.android.domain.Units
import dev.tasky.android.ui.LocalVolumeKeyHost
import dev.tasky.android.ui.VolumeKeyHost
import dev.tasky.android.ui.components.TaskyTopAppBar
import dev.tasky.android.ui.meals.ScaledIngredient
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Cooking mode: the ingredients to gather, then one step per page (swipe, the buttons or the
 * volume keys), timers from the step text, and a last "done" page. Keeps the screen on.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CookingScreen(vm: CookingViewModel, onClose: () -> Unit) {
    val s by vm.state.collectAsState()
    val timerList by vm.timers.timers.collectAsState()
    val pageCount = s.steps.size + 2
    val pager = rememberPagerState { pageCount }
    val scope = rememberCoroutineScope()
    var overview by rememberSaveable { mutableStateOf(false) }

    // The phone stays awake while cooking mode is open.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    fun go(page: Int) {
        scope.launch { pager.animateScrollToPage(page.coerceIn(0, pageCount - 1)) }
    }

    // Volume up = next, volume down = back, only while this screen is shown.
    val host = LocalVolumeKeyHost.current ?: LocalActivity.current as? VolumeKeyHost
    val onVolume by rememberUpdatedState<(Boolean) -> Unit> { up -> go(pager.currentPage + if (up) 1 else -1) }
    DisposableEffect(host) {
        host?.volumeKeys = { up -> onVolume(up) }
        onDispose { host?.volumeKeys = null }
    }

    // Timers tick here too, so a finished one shows at once even if the service is slow.
    var now by remember { mutableLongStateOf(vm.timers.now()) }
    val anyRunning = timerList.any { it.running }
    LaunchedEffect(anyRunning, timerList) {
        now = vm.timers.now()
        while (anyRunning) {
            delay(250)
            now = vm.timers.now()
            vm.timers.finishDue()
        }
    }

    // Ask for notifications the moment the first timer starts (Android 13+).
    val context = LocalContext.current
    var askedForNotifications by rememberSaveable { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val stepWord = stringResource(R.string.cook_step_short)
    fun startTimer(step: CookStep, d: StepDuration) {
        vm.startTimer(d, "$stepWord ${step.number}")
        if (Build.VERSION.SDK_INT >= 33 && !askedForNotifications &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedForNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(
        topBar = {
            TaskyTopAppBar(
                title = { Text(s.meal?.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, stringResource(R.string.cook_close)) }
                },
                actions = {
                    if (s.steps.isNotEmpty()) {
                        IconButton(onClick = { overview = true }) {
                            Icon(Icons.AutoMirrored.Filled.FormatListBulleted, stringResource(R.string.cook_overview))
                        }
                    }
                },
            )
        },
        bottomBar = {
            Column(Modifier.navigationBarsPadding()) {
                TimerBar(timerList, now, vm.timers)
                val page = pager.currentPage
                when {
                    page == 0 -> Box(Modifier.fillMaxWidth().padding(16.dp)) {
                        Button(
                            onClick = { go(1) },
                            enabled = s.steps.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        ) { Text(stringResource(R.string.cook_start), style = MaterialTheme.typography.titleMedium) }
                    }
                    page <= s.steps.size -> StepNavigation(s.steps[page - 1], s.stepCount, page, s.steps.size, onBack = { go(page - 1) }, onNext = { go(page + 1) })
                }
            }
        },
    ) { padding ->
        if (!s.loaded) return@Scaffold
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize().padding(padding),
            beyondViewportPageCount = 1,
        ) { page ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
                    when {
                        page == 0 -> GatherPage(s, vm::toggle)
                        page <= s.steps.size -> StepPage(s.steps[page - 1]) { d -> startTimer(s.steps[page - 1], d) }
                        else -> DonePage(onClose = onClose, onLastStep = { go(s.steps.size) })
                    }
                }
            }
        }
    }

    if (overview) {
        ModalBottomSheet(onDismissRequest = { overview = false }) {
            Overview(s, pager) { page ->
                overview = false
                go(page)
            }
        }
    }

    timerList.firstOrNull { it.finished }?.let { done ->
        val name = done.name.ifBlank { stringResource(R.string.cook_timer_unnamed) }
        AlertDialog(
            onDismissRequest = { vm.timers.remove(done.id) },
            icon = { Icon(Icons.Filled.Timer, null) },
            title = { Text(stringResource(R.string.cook_timer_done_title, name)) },
            text = { Text(stringResource(R.string.cook_timer_done_text, KitchenTimers.format(done.totalMs))) },
            confirmButton = { Button(onClick = { vm.timers.remove(done.id) }) { Text(stringResource(R.string.cook_timer_stop)) } },
            dismissButton = { TextButton(onClick = { vm.timers.addMinute(done.id) }) { Text(stringResource(R.string.cook_timer_add_minute)) } },
        )
    }
}

@Composable
private fun PageTitle(text: String) {
    Text(text, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
}

@Composable
private fun GatherPage(s: CookingState, onToggle: (String) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageTitle(stringResource(R.string.cook_gather_title))
        Text(
            pluralStringResource(R.plurals.cook_for_servings, s.servings, s.servings),
            style = MaterialTheme.typography.bodyLarge,
            color = LocalContentColor.current.copy(alpha = 0.8f),
        )
        if (s.sections.isEmpty()) Text(stringResource(R.string.meals_no_ingredients), style = MaterialTheme.typography.bodyLarge)
        s.sections.forEach { section ->
            Column {
                section.title?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp).semantics { heading() },
                    )
                }
                section.entries.forEach { line ->
                    val checked = line.row.id in s.ticked
                    val amount = Units.formatAmount(line.amount, line.unit)
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle(line.row.id) }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        val faded = if (checked) LocalContentColor.current.copy(alpha = 0.55f) else LocalContentColor.current
                        val strike = if (checked) TextDecoration.LineThrough else null
                        Text(
                            amount,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = faded,
                            textDecoration = strike,
                            modifier = Modifier.padding(start = 12.dp).widthIn(min = 88.dp),
                        )
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(line.itemName, style = MaterialTheme.typography.titleMedium, color = faded, textDecoration = strike)
                            line.row.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = faded) }
                        }
                    }
                }
            }
        }
    }
}

/** "Onion · 2 pcs, Olive oil · 2 tbsp". */
internal fun ingredientLine(ingredients: List<ScaledIngredient>): String = ingredients.joinToString(", ") { i ->
    val amount = Units.formatAmount(i.amount, i.unit)
    if (amount.isBlank()) i.itemName else "${i.itemName} · $amount"
}

/** Step text with its durations as links that start a timer. */
internal fun stepText(text: String, durations: List<StepDuration>, linkStyle: SpanStyle, onTimer: (StepDuration) -> Unit): AnnotatedString =
    buildAnnotatedString {
        var at = 0
        for (d in durations) {
            append(text.substring(at, d.start))
            withLink(LinkAnnotation.Clickable("timer:${d.start}", TextLinkStyles(linkStyle)) { onTimer(d) }) {
                append(text.substring(d.start, d.end))
            }
            at = d.end
        }
        append(text.substring(at))
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepPage(step: CookStep, onTimer: (StepDuration) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        step.section?.let {
            Text(
                it,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() },
            )
        }
        val linkStyle = SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline)
        Text(
            stepText(step.text, step.durations, linkStyle, onTimer),
            style = MaterialTheme.typography.headlineSmall.copy(lineHeight = MaterialTheme.typography.headlineMedium.lineHeight),
        )
        if (step.durations.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                step.durations.forEach { d ->
                    val label = listOf(d.name, KitchenTimers.format(d.seconds * 1000L)).filter { it.isNotBlank() }.joinToString(" · ")
                    val description = stringResource(R.string.cook_start_timer, label)
                    AssistChip(
                        onClick = { onTimer(d) },
                        label = { Text(label, style = MaterialTheme.typography.titleMedium) },
                        leadingIcon = { Icon(Icons.Filled.Timer, null, Modifier.size(AssistChipDefaults.IconSize)) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
                    )
                }
            }
        }
        if (step.ingredients.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.cook_step_ingredients), style = MaterialTheme.typography.labelLarge)
                    Text(ingredientLine(step.ingredients), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun StepNavigation(step: CookStep, stepCount: Int, page: Int, pages: Int, onBack: () -> Unit, onNext: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val label = if (step.parts > 1) {
            stringResource(R.string.cook_progress_part, step.number, stepCount, step.part, step.parts)
        } else {
            stringResource(R.string.cook_progress, step.number, stepCount)
        }
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        LinearProgressIndicator(progress = { page.toFloat() / pages }, modifier = Modifier.fillMaxWidth().semantics { stateDescription = label })
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onBack, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
                Text(stringResource(R.string.cook_back), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
            }
            Button(onClick = onNext, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Text(
                    stringResource(if (page == pages) R.string.cook_finish else R.string.cook_next),
                    Modifier.padding(end = 8.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                Icon(Icons.AutoMirrored.Filled.ArrowForward, null)
            }
        }
    }
}

@Composable
private fun DonePage(onClose: () -> Unit, onLastStep: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Icon(Icons.Filled.CheckCircle, null, Modifier.size(96.dp), tint = MaterialTheme.colorScheme.primary)
        PageTitle(stringResource(R.string.cook_done_title))
        Text(stringResource(R.string.cook_done_text), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.size(8.dp))
        Button(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Text(stringResource(R.string.cook_back_to_meal), style = MaterialTheme.typography.titleMedium)
        }
        FilledTonalButton(onClick = onLastStep, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Text(stringResource(R.string.cook_last_step), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun Overview(s: CookingState, pager: PagerState, onJump: (Int) -> Unit) {
    val current = pager.currentPage
    LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        item {
            Text(
                stringResource(R.string.cook_overview),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() },
            )
        }
        item { OverviewRow(null, stringResource(R.string.cook_gather_title), current == 0) { onJump(0) } }
        var lastSection: String? = null
        s.steps.forEachIndexed { i, step ->
            if (step.section != null && step.section != lastSection) {
                val title = step.section
                item {
                    HorizontalDivider(Modifier.padding(top = 8.dp))
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() },
                    )
                }
            }
            lastSection = step.section
            val number = if (step.parts > 1) "${step.number}.${step.part}" else "${step.number}"
            item { OverviewRow(number, step.text, current == i + 1) { onJump(i + 1) } }
        }
    }
}

@Composable
private fun OverviewRow(number: String?, text: String, current: Boolean, onClick: () -> Unit) {
    val currentLabel = stringResource(R.string.cook_current_step)
    ListItem(
        leadingContent = number?.let { { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary) } },
        headlineContent = { Text(text, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge) },
        colors = if (current) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else ListItemDefaults.colors(),
        modifier = Modifier.clickable(onClick = onClick).semantics { if (current) stateDescription = currentLabel },
    )
}

/** Running, paused and finished timers, on every page; tap one for its actions. */
@Composable
internal fun TimerBar(timers: List<KitchenTimer>, now: Long, controller: CookingTimers) {
    if (timers.isEmpty()) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            timers.forEach { t -> TimerChip(t, now, controller) }
        }
    }
}

@Composable
private fun TimerChip(t: KitchenTimer, now: Long, controller: CookingTimers) {
    var menu by remember { mutableStateOf(false) }
    val name = t.name.ifBlank { stringResource(R.string.cook_timer_unnamed) }
    val left = if (t.finished) stringResource(R.string.cook_timer_done_short) else KitchenTimers.format(t.remainingMs(now))
    val state = when {
        t.finished -> stringResource(R.string.cook_timer_done_short)
        t.paused -> stringResource(R.string.cook_timer_paused)
        else -> stringResource(R.string.cook_timer_running)
    }
    val colors = when {
        t.finished -> MaterialTheme.colorScheme.errorContainer
        t.paused -> MaterialTheme.colorScheme.surfaceVariant
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    Box {
        Surface(
            color = colors,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.heightIn(min = 48.dp).clickable(onClickLabel = stringResource(R.string.cook_timer_actions)) { menu = true }
                .semantics { stateDescription = state },
        ) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (t.paused) Icons.Filled.Pause else Icons.Filled.Timer, null, Modifier.size(20.dp))
                Text(name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(left, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (t.running) {
                DropdownMenuItem(text = { Text(stringResource(R.string.cook_timer_pause)) }, leadingIcon = { Icon(Icons.Filled.Pause, null) }, onClick = {
                    controller.pause(t.id)
                    menu = false
                })
            }
            if (t.paused) {
                DropdownMenuItem(text = { Text(stringResource(R.string.cook_timer_resume)) }, leadingIcon = { Icon(Icons.Filled.PlayArrow, null) }, onClick = {
                    controller.resume(t.id)
                    menu = false
                })
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.cook_timer_add_minute)) }, leadingIcon = { Icon(Icons.Filled.Add, null) }, onClick = {
                controller.addMinute(t.id)
                menu = false
            })
            DropdownMenuItem(
                text = { Text(stringResource(if (t.finished) R.string.cook_timer_stop else R.string.cook_timer_cancel)) },
                leadingIcon = { Icon(Icons.Filled.Close, null) },
                onClick = {
                    controller.remove(t.id)
                    menu = false
                },
            )
        }
    }
}
