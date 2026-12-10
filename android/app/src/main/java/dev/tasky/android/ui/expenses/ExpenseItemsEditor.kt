package dev.tasky.android.ui.expenses

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.tasky.android.R
import dev.tasky.android.domain.ExpenseLines
import dev.tasky.android.domain.Expenses
import dev.tasky.android.domain.LineDraft
import dev.tasky.android.domain.LineInput
import dev.tasky.android.domain.Money
import dev.tasky.android.ui.components.AdjustResizeForIme
import java.util.UUID
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.HideImage
import androidx.compose.material.icons.filled.Image
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import java.io.File

/*
 * The "Itemize" part of the expense editor: receipt lines with name, price and the people who
 * share each one, then what's left for the expense's own people and what everyone owes. The same
 * rules as the web client's ExpenseItemsEditor.svelte (docs/fixtures/expense-line-split.json).
 */

/** The typed lines, blank ones left out: the valid ones in order, and the keys of invalid ones. */
internal class ParsedLines(val valid: List<LineInput>, val invalid: Set<String>)

internal fun parseLines(lines: List<LineDraft>, currency: String): ParsedLines {
    val code = currency.trim().uppercase()
    val parsed = lines.filterNot { it.isBlank }.map { it.key to if (Money.isValidCode(code)) ExpenseLines.parse(it, code) else null }
    return ParsedLines(parsed.mapNotNull { it.second }, parsed.filter { it.second == null }.map { it.first }.toSet())
}

internal fun newLineDraft(split: List<String>) = LineDraft(UUID.randomUUID().toString(), null, "", "", split)

/** Keeps the editor's lines across configuration changes. */
internal val LineDraftsSaver: Saver<List<LineDraft>, Any> = listSaver(
    save = { lines -> lines.flatMap { listOf(it.key, it.id.orEmpty(), it.name, it.amount, it.split.joinToString(",")) } },
    restore = { flat ->
        flat.map { it as String }.chunked(5).map { (key, id, name, amount, split) ->
            LineDraft(key, id.ifEmpty { null }, name, amount, split.split(',').filter(String::isNotEmpty))
        }
    },
)

/** `Anna`, `Anna and Ben`, `Anna, Ben and Cleo`; "everyone" for the whole household. */
@Composable
internal fun peopleText(s: ExpensesState, users: List<String>): String {
    if (s.memberIds.size > 1 && users.toSet() == s.memberIds.toSet()) return stringResource(R.string.expense_everyone)
    val unknown = stringResource(R.string.someone)
    val names = s.inMemberOrder(users.distinct()).map { s.name(it) ?: unknown }
    return when (names.size) {
        0 -> stringResource(R.string.expense_nobody)
        1 -> names[0]
        else -> stringResource(R.string.expense_names_and, names.dropLast(1).joinToString(", "), names.last())
    }
}

/** "Rest, shared by …" (highlighted when negative) and each person's share. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ItemsSummary(s: ExpensesState, currency: String, amountMinor: Long?, split: List<String>, valid: List<LineInput>) {
    if (amountMinor == null || !Money.isValidCode(currency)) return
    val rest = Expenses.remainder(amountMinor, valid)
    val restPeople = peopleText(s, split)
    val negative = rest < 0
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Surface(
            color = if (negative) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = if (negative) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.expense_rest, restPeople),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(Money.format(rest, currency), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            }
        }
        if (negative) {
            Text(
                stringResource(R.string.expense_rest_negative, restPeople),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (split.isNotEmpty()) {
            val owed = Expenses.expenseShares(amountMinor, split, valid)
            val unknown = stringResource(R.string.someone)
            Text(stringResource(R.string.expense_shares), style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                s.inMemberOrder(owed.keys).forEach { user ->
                    Text(
                        "${s.name(user) ?: unknown} ${Money.format(owed.getValue(user), currency)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

private enum class Field { Name, Amount }

/**
 * Full-screen list of the expense's lines. Long receipts stay usable: the list is lazy, the
 * keyboard's "next" goes from name to price to the next line (adding one after the last), and
 * the people of each line are compact chips: tap to toggle, long-press for only that person.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ItemsEditor(
    s: ExpensesState,
    lines: List<LineDraft>,
    onLines: (List<LineDraft>) -> Unit,
    currency: String,
    amountMinor: Long?,
    split: List<String>,
    /** Line to focus when the editor opens (a new one). */
    initialFocus: String?,
    onDone: () -> Unit,
    /** A scanned receipt's photo, shown above (or, in landscape, beside) the lines to compare them. */
    photo: File? = null,
    /** Items minus total while a scan's lines don't add up ([Receipts.mismatch]). */
    mismatch: Long? = null,
) {
    val code = currency.trim().uppercase()
    val parsed = parseLines(lines, code)
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    var pending by remember { mutableStateOf(initialFocus?.let { it to Field.Name }) }
    var showPhoto by rememberSaveable { mutableStateOf(true) }
    // The household's members, plus anyone a line names who isn't a member any more.
    fun people(l: LineDraft) = s.memberIds + l.split.filter { it !in s.memberIds }
    val newSplit = s.memberIds.filter { it in split }.ifEmpty { s.memberIds }
    fun update(key: String, change: (LineDraft) -> LineDraft) = onLines(lines.map { if (it.key == key) change(it) else it })
    fun addLine() {
        val line = newLineDraft(newSplit)
        onLines(lines + line)
        pending = line.key to Field.Name
    }

    // A line below the visible part isn't composed, so scroll to it before it can take focus.
    LaunchedEffect(pending) {
        val key = pending?.first ?: return@LaunchedEffect
        val index = lines.indexOfFirst { it.key == key }
        if (index >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == index }) listState.scrollToItem(index)
    }

    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        AdjustResizeForIme()
        Surface(Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = onDone) { Icon(Icons.Filled.Close, stringResource(R.string.action_close)) }
                        },
                        title = {
                            Column {
                                Text(stringResource(R.string.expense_items_title))
                                Text(
                                    pluralStringResource(R.plurals.expense_items_count, parsed.valid.size, parsed.valid.size) +
                                        if (Money.isValidCode(code)) ", " + Money.format(parsed.valid.sumOf { it.amountMinor }, code) else "",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        },
                        actions = {
                            if (photo != null) {
                                IconButton(onClick = { showPhoto = !showPhoto }) {
                                    Icon(
                                        if (showPhoto) Icons.Filled.HideImage else Icons.Filled.Image,
                                        stringResource(if (showPhoto) R.string.scan_hide_photo else R.string.scan_show_photo),
                                    )
                                }
                            }
                            TextButton(onClick = onDone) { Text(stringResource(R.string.action_done)) }
                        },
                    )
                },
                bottomBar = {
                    Surface(tonalElevation = 3.dp) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (mismatch != null && Money.isValidCode(code)) MismatchWarning(mismatch, code)
                            ItemsSummary(s, code, amountMinor, split, parsed.valid)
                        }
                    }
                },
            ) { padding ->
                val shownPhoto = photo?.takeIf { showPhoto }
                val window = LocalWindowInfo.current.containerSize
                val landscape = window.width > window.height
                val list: @Composable (Modifier, PaddingValues) -> Unit = { listModifier, listPadding -> LazyColumn(
                    state = listState,
                    modifier = listModifier,
                    contentPadding = listPadding,
                ) {
                    itemsIndexed(lines, key = { _, l -> l.key }) { i, l ->
                        LineRow(
                            s = s,
                            line = l,
                            people = people(l),
                            invalid = l.key in parsed.invalid,
                            last = i == lines.lastIndex,
                            focus = pending?.takeIf { it.first == l.key }?.second,
                            onFocused = { pending = null },
                            onChange = { change -> update(l.key, change) },
                            onNext = { field ->
                                when {
                                    field == Field.Name -> pending = l.key to Field.Amount
                                    i + 1 < lines.size -> pending = lines[i + 1].key to Field.Name
                                    !l.isBlank -> addLine()
                                    else -> focusManager.clearFocus()
                                }
                            },
                            onMove = { by ->
                                val j = i + by
                                if (j in lines.indices) onLines(lines.toMutableList().apply { add(j, removeAt(i)) })
                            },
                            canMoveUp = i > 0,
                            canMoveDown = i < lines.lastIndex,
                            onRemove = { onLines(lines.filterNot { it.key == l.key }) },
                        )
                        HorizontalDivider()
                    }
                    item(key = "add") {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = ::addLine) {
                                Icon(Icons.Filled.Add, null, Modifier.padding(end = 8.dp))
                                Text(stringResource(R.string.expense_item_add))
                            }
                            Text(
                                stringResource(R.string.expense_items_help),
                                style = MaterialTheme.typography.bodySmall,
                                color = LocalContentColor.current.copy(alpha = 0.72f),
                            )
                        }
                    }
                } }
                val listPadding = PaddingValues(bottom = padding.calculateBottomPadding() + 16.dp, top = 8.dp)
                when {
                    shownPhoto == null -> list(
                        Modifier.fillMaxSize(),
                        PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 16.dp),
                    )
                    landscape -> Row(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
                        ReceiptPhotoView(shownPhoto, Modifier.weight(0.45f).fillMaxHeight())
                        list(Modifier.weight(0.55f).fillMaxHeight(), listPadding)
                    }
                    else -> Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
                        ReceiptPhotoView(shownPhoto, Modifier.fillMaxWidth().weight(0.42f))
                        list(Modifier.fillMaxWidth().weight(0.58f), listPadding)
                    }
                }
            }
        }
    }
}

/** "Check the items." while a scanned receipt's lines don't add up to its total ([difference] = items − total). */
@Composable
internal fun MismatchWarning(difference: Long, currency: String, modifier: Modifier = Modifier) {
    val by = Money.format(kotlin.math.abs(difference), currency)
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.small,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(4.dp).fillMaxHeight().background(MaterialTheme.colorScheme.error))
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(stringResource(R.string.scan_mismatch_title)) }
                    append(" ")
                    append(stringResource(if (difference > 0) R.string.scan_mismatch_more else R.string.scan_mismatch_less, by))
                },
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LineRow(
    s: ExpensesState,
    line: LineDraft,
    people: List<String>,
    invalid: Boolean,
    last: Boolean,
    focus: Field?,
    onFocused: () -> Unit,
    onChange: ((LineDraft) -> LineDraft) -> Unit,
    onNext: (Field) -> Unit,
    onMove: (Int) -> Unit,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onRemove: () -> Unit,
) {
    val nameFocus = remember { FocusRequester() }
    val amountFocus = remember { FocusRequester() }
    LaunchedEffect(focus) {
        if (focus == null) return@LaunchedEffect
        withFrameNanos { }
        runCatching { (if (focus == Field.Name) nameFocus else amountFocus).requestFocus() }
        onFocused()
    }
    val unknown = stringResource(R.string.someone)
    var menu by remember { mutableStateOf(false) }
    val done = last && line.isBlank

    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = line.name,
                onValueChange = { v -> onChange { it.copy(name = v.take(ExpenseLines.MAX_NAME)) } },
                placeholder = { Text(stringResource(R.string.expense_item_name)) },
                singleLine = true,
                isError = invalid && line.name.isBlank(),
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { onNext(Field.Name) }),
                modifier = Modifier.weight(1f).focusRequester(nameFocus),
            )
            OutlinedTextField(
                value = line.amount,
                onValueChange = { v -> onChange { it.copy(amount = v) } },
                placeholder = { Text(stringResource(R.string.expense_item_price)) },
                singleLine = true,
                isError = invalid && line.name.isNotBlank(),
                textStyle = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.End),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = if (done) ImeAction.Done else ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { onNext(Field.Amount) }, onDone = { onNext(Field.Amount) }),
                modifier = Modifier.width(104.dp).focusRequester(amountFocus),
            )
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.expense_item_more)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    // Number keyboards often have no minus key.
                    val negative = line.amount.trimStart().startsWith('-') || line.amount.trimStart().startsWith('−')
                    DropdownMenuItem(
                        text = { Text(stringResource(if (negative) R.string.expense_item_make_positive else R.string.expense_item_negate)) },
                        leadingIcon = { Icon(Icons.Filled.RemoveCircleOutline, null) },
                        onClick = {
                            menu = false
                            onChange {
                                val text = it.amount.trim()
                                it.copy(amount = if (negative) text.drop(1).trimStart() else "-$text")
                            }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.editor_move_up)) },
                        leadingIcon = { Icon(Icons.Filled.ArrowUpward, null) },
                        enabled = canMoveUp,
                        onClick = { menu = false; onMove(-1) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.editor_move_down)) },
                        leadingIcon = { Icon(Icons.Filled.ArrowDownward, null) },
                        enabled = canMoveDown,
                        onClick = { menu = false; onMove(1) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.expense_item_remove)) },
                        leadingIcon = { Icon(Icons.Filled.Delete, null) },
                        onClick = { menu = false; onRemove() },
                    )
                }
            }
        }
        if (people.size > 1) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                people.forEach { user ->
                    val name = s.name(user) ?: unknown
                    MemberChip(
                        label = name,
                        selected = user in line.split,
                        onLongClickLabel = stringResource(R.string.expense_item_only, name),
                        onClick = {
                            onChange { l ->
                                l.copy(split = if (user in l.split) l.split - user else people.filter { it == user || it in l.split })
                            }
                        },
                        onLongClick = { onChange { it.copy(split = listOf(user)) } },
                    )
                }
            }
        }
        if (line.split.isEmpty()) {
            Text(stringResource(R.string.expense_split_error), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

/** A compact person chip: tap toggles, long-press picks only this person. */
@Composable
private fun MemberChip(label: String, selected: Boolean, onLongClickLabel: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val shape = MaterialTheme.shapes.small
    Surface(
        shape = shape,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .clip(shape)
            .semantics { this.selected = selected }
            .combinedClickable(
                role = Role.Checkbox,
                onClick = onClick,
                onLongClickLabel = onLongClickLabel,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            ),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selected) Icon(Icons.Filled.Check, null, Modifier.padding(end = 2.dp).size(14.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
