package dev.tasky.android.ui.expenses

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tasky.android.R
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.ExpenseLineRow
import dev.tasky.android.data.db.ExpenseRow
import dev.tasky.android.domain.ExpenseLines
import dev.tasky.android.domain.Expenses
import dev.tasky.android.domain.Money
import dev.tasky.android.domain.Transfer
import dev.tasky.android.ui.TaskySnackbarHost
import dev.tasky.android.ui.components.EntryDialog
import dev.tasky.android.ui.components.Picker
import dev.tasky.android.ui.components.SuggestionField
import dev.tasky.android.ui.components.TaskyTopAppBar
import dev.tasky.android.ui.components.TextLine
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalResources
import dev.tasky.android.domain.Receipts
import dev.tasky.android.ui.LocalSnackbarHostState
import dev.tasky.android.ui.ReceiptContext
import dev.tasky.android.ui.receiptErrorMessage
import kotlinx.coroutines.launch

private sealed interface ExpenseDialog {
    data class Edit(val row: ExpenseRow?) : ExpenseDialog
    data class Payment(val row: ExpenseRow?, val suggested: Transfer? = null) : ExpenseDialog
    data object SettleUp : ExpenseDialog
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpensesScreen(vm: ExpensesViewModel) {
    val s by vm.state.collectAsState()
    val scan by vm.scan.collectAsState()
    val availability by vm.scanAvailability.collectAsState()
    var dialog by remember { mutableStateOf<ExpenseDialog?>(null) }
    val dayFormat = remember { DateTimeFormatter.ofPattern("EEE, d MMM", Locale.getDefault()) }
    val snackbar = LocalSnackbarHostState.current
    val scope = rememberCoroutineScope()
    val offlineText = stringResource(R.string.scan_offline)
    // A photo from "Scan receipt" opens (or fills) the new expense.
    val capture = rememberReceiptCapture { photo ->
        if (dialog != ExpenseDialog.Edit(null)) {
            vm.discardScan()
            dialog = ExpenseDialog.Edit(null)
        }
        vm.scanReceipt(photo)
    }

    Scaffold(
        snackbarHost = { TaskySnackbarHost() },
        topBar = { TaskyTopAppBar(title = { Text(stringResource(R.string.expenses_title)) }) },
        floatingActionButton = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (availability != ScanAvailability.Hidden) {
                    val ready = availability == ScanAvailability.Ready
                    SmallFloatingActionButton(
                        onClick = { if (ready) capture.start() else scope.launch { snackbar.showSnackbar(offlineText) } },
                        containerColor = if (ready) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = if (ready) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    ) {
                        Icon(Icons.Filled.DocumentScanner, stringResource(R.string.scan_receipt))
                    }
                }
                ExtendedFloatingActionButton(
                    onClick = {
                        vm.discardScan()
                        dialog = ExpenseDialog.Edit(null)
                    },
                    icon = { Icon(Icons.Filled.Add, null) },
                    text = { Text(stringResource(R.string.expense_new)) },
                )
            }
        },
    ) { padding ->
        if (s.isEmpty) {
            Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.expenses_empty), style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 96.dp)) {
                if (s.balances.isNotEmpty()) {
                    item(key = "balances") {
                        BalancesCard(s, onSettleUp = { dialog = ExpenseDialog.SettleUp })
                    }
                }
                s.months.forEach { group ->
                    item(key = "m-${group.month}") { MonthHeader(group, s.myUserId != null) }
                    items(group.expenses, key = { it.id }) { e ->
                        ExpenseItem(e, s, dayFormat) {
                            dialog = if (e.isSettlement) ExpenseDialog.Payment(e) else ExpenseDialog.Edit(e)
                        }
                    }
                }
            }
        }
    }

    when (val d = dialog) {
        null -> Unit
        is ExpenseDialog.Edit -> ExpenseEditor(
            s, d.row,
            onDismiss = { vm.discardScan(); dialog = null },
            onSave = { input, baseLines -> vm.save(d.row, input, baseLines); vm.discardScan(); dialog = null },
            onDelete = { vm.delete(it); dialog = null },
            scanning = if (d.row == null) {
                ScanControls(
                    scan, availability, onScan = capture::start, onCancel = { vm.cancelScan() },
                    owner = s.members.any { it.userId == s.myUserId && it.role == "owner" },
                )
            } else {
                null
            },
        )
        is ExpenseDialog.Payment -> PaymentEditor(
            s, d.row, d.suggested,
            onDismiss = { dialog = null },
            onSave = { from, to, amount, currency, date -> vm.recordSettlement(d.row, from, to, amount, currency, date); dialog = null },
            onDelete = { vm.delete(it); dialog = null },
        )
        ExpenseDialog.SettleUp -> SettleUpDialog(
            s,
            onDismiss = { dialog = null },
            onPick = { dialog = ExpenseDialog.Payment(null, it) },
        )
    }
}

@Composable
private fun BalancesCard(s: ExpensesState, onSettleUp: () -> Unit) {
    val unknown = stringResource(R.string.someone)
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            s.balances.forEach { cb ->
                Text(
                    if (s.balances.size > 1) stringResource(R.string.balances_title_currency, cb.currency) else stringResource(R.string.balances_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                cb.members.forEach { (user, net) ->
                    val name = s.name(user) ?: unknown
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (user == s.myUserId) stringResource(R.string.household_you, name) else name,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val amount = Money.format(kotlin.math.abs(net), cb.currency)
                        when {
                            net > 0 -> Text(stringResource(R.string.balance_gets_back, amount), color = MaterialTheme.colorScheme.primary)
                            net < 0 -> Text(stringResource(R.string.balance_owes, amount), color = MaterialTheme.colorScheme.error)
                            else -> Text(stringResource(R.string.balance_settled), color = LocalContentColor.current.copy(alpha = 0.72f))
                        }
                    }
                }
            }
            if (s.balances.any { it.transfers.isNotEmpty() }) {
                TextButton(onClick = onSettleUp, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.settle_up)) }
            } else {
                Text(
                    stringResource(R.string.balances_all_settled),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun MonthHeader(group: MonthGroup, showMyShare: Boolean) {
    val locale = LocalConfiguration.current.locales[0]
    val title = group.month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale)
        .replaceFirstChar { it.titlecase(locale) } + " " + group.month.year
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            if (group.spent.isNotEmpty()) {
                Text(stringResource(R.string.expenses_month_spent, Money.formatAll(group.spent)), style = MaterialTheme.typography.labelLarge)
            }
        }
        if (showMyShare && group.myShare.isNotEmpty()) {
            Text(
                stringResource(R.string.expenses_month_your_share, Money.formatAll(group.myShare)),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.align(Alignment.End),
            )
        }
        HorizontalDivider(Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun ExpenseItem(e: ExpenseRow, s: ExpensesState, dayFormat: DateTimeFormatter, onClick: () -> Unit) {
    val unknown = stringResource(R.string.someone)
    val payer = s.name(e.paidBy) ?: unknown
    val day = runCatching { LocalDate.parse(e.date).format(dayFormat) }.getOrDefault(e.date)
    val amount = Money.format(e.amountMinor, e.currency)
    if (e.isSettlement) {
        val to = e.participants.firstOrNull()?.let { s.name(it) } ?: unknown
        ListItem(
            modifier = Modifier.clickable(onClick = onClick),
            leadingContent = { Icon(Icons.Filled.SwapHoriz, null) },
            overlineContent = { Text(day) },
            headlineContent = { Text(stringResource(R.string.settlement_title, payer, to)) },
            trailingContent = { Text(amount, style = MaterialTheme.typography.bodyLarge) },
        )
        return
    }
    val lines = s.linesOf(e.id)
    val shares = Expenses.expenseShares(e, lines)
    val everyone = s.memberIds.isNotEmpty() && e.participants.toSet() == s.memberIds.toSet()
    val split = when {
        lines.isNotEmpty() -> stringResource(R.string.expense_paid, payer)
        everyone -> stringResource(R.string.expense_paid_shared_everyone, payer)
        e.participants.size == 1 -> stringResource(R.string.expense_paid_for, payer, s.name(e.participants[0]) ?: unknown)
        else -> stringResource(R.string.expense_paid_shared, payer, e.participants.joinToString(", ") { s.name(it) ?: unknown })
    }
    // Itemized: what each person owes, e.g. `Anna €19.26 · Ben €23.24` (zero shares left out).
    val perPerson = if (lines.isEmpty()) null else s.inMemberOrder(shares.filterValues { it != 0L }.keys)
        .joinToString(" · ") { "${s.name(it) ?: unknown} ${Money.format(shares.getValue(it), e.currency)}" }
    val mine = s.myUserId?.let { shares[it] }
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        overlineContent = { Text(listOfNotNull(day, e.category).joinToString(" · ")) },
        headlineContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(e.description, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (lines.isNotEmpty()) ItemsMarker(lines.size)
            }
        },
        supportingContent = {
            Column {
                Text(split, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (perPerson != null) Text(perPerson, style = MaterialTheme.typography.bodySmall)
            }
        },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                Text(amount, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                if (mine != null && mine != e.amountMinor) {
                    Text(stringResource(R.string.expense_your_share, Money.format(mine, e.currency)), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
    )
}

/** The typed amount in minor units, or null while amount or currency are invalid. */
private fun parseAmount(amount: String, currency: String): Long? {
    val code = currency.trim().uppercase()
    return if (Money.isValidCode(code)) Money.parse(amount, code) else null
}

/** Amount and currency side by side. */
@Composable
private fun MoneyFields(amount: String, onAmount: (String) -> Unit, currency: String, onCurrency: (String) -> Unit) {
    val code = currency.trim().uppercase()
    val parsed = parseAmount(amount, currency)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = amount,
            onValueChange = onAmount,
            label = { Text(stringResource(R.string.field_amount)) },
            singleLine = true,
            isError = amount.isNotBlank() && parsed == null && Money.isValidCode(code),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = currency,
            onValueChange = { onCurrency(it.filter(Char::isLetter).take(3).uppercase()) },
            label = { Text(stringResource(R.string.expense_currency)) },
            singleLine = true,
            isError = !Money.isValidCode(code),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Next),
            modifier = Modifier.width(96.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateButton(date: String, onDate: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val format = remember { DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.getDefault()) }
    val day = runCatching { LocalDate.parse(date) }.getOrDefault(LocalDate.now())
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.CalendarMonth, null, Modifier.padding(end = 8.dp))
        Text(day.format(format))
    }
    if (open) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = day.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { onDate(Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate().toString()) }
                    open = false
                }) { Text(stringResource(R.string.action_done)) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.action_cancel)) } },
        ) { DatePicker(picker) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpenseEditor(
    s: ExpensesState,
    row: ExpenseRow?,
    onDismiss: () -> Unit,
    onSave: (TaskyRepository.ExpenseInput, baseLines: List<ExpenseLineRow>) -> Unit,
    onDelete: (ExpenseRow) -> Unit,
    /** Receipt scanning, for new expenses of households that have it. */
    scanning: ScanControls? = null,
) {
    val fallbackPayer = s.myUserId ?: s.memberIds.firstOrNull()
    var description by rememberSaveable { mutableStateOf(row?.description.orEmpty()) }
    var currency by rememberSaveable { mutableStateOf(row?.currency ?: s.defaultCurrency) }
    var amount by rememberSaveable { mutableStateOf(row?.let { Money.toInput(it.amountMinor, it.currency) }.orEmpty()) }
    var date by rememberSaveable { mutableStateOf(row?.date ?: LocalDate.now().toString()) }
    var paidBy by rememberSaveable { mutableStateOf(row?.paidBy ?: fallbackPayer) }
    // New expenses are shared by the whole household until someone is deselected.
    var split by rememberSaveable { mutableStateOf(row?.participants ?: s.memberIds.ifEmpty { listOfNotNull(fallbackPayer) }) }
    var category by rememberSaveable { mutableStateOf(row?.category.orEmpty()) }
    var note by rememberSaveable { mutableStateOf(row?.note.orEmpty()) }
    // The lines as the editor opened, so saving sends only what was changed here.
    val baseLines = remember(row?.id) { row?.let { s.linesOf(it.id) }.orEmpty() }
    var lines by rememberSaveable(stateSaver = LineDraftsSaver) {
        mutableStateOf(baseLines.map { ExpenseLines.draft(UUID.randomUUID().toString(), it, row!!.currency) })
    }
    var itemsOpen by rememberSaveable { mutableStateOf(false) }
    var focusLine by remember { mutableStateOf<String?>(null) }
    val parsedLines = parseLines(lines, currency)
    val itemized = lines.isNotEmpty()
    // A scan's draft fills in the fields once (the token survives rotation, so it isn't applied again).
    var appliedScan by rememberSaveable { mutableLongStateOf(0L) }
    var scanMismatch by rememberSaveable { mutableStateOf(false) }
    val receiptName = stringResource(R.string.scan_default_description)
    val scanResult = scanning?.state?.result
    LaunchedEffect(scanResult?.token) {
        if (scanResult == null || scanResult.token == appliedScan) return@LaunchedEffect
        appliedScan = scanResult.token
        val people = (s.memberIds.filter { it in split } + split.filter { it !in s.memberIds }).ifEmpty { s.memberIds }
        val form = Receipts.form(scanResult.draft, people, LocalDate.now().toString(), receiptName)
        if (description.isBlank()) description = form.description
        amount = form.amount
        currency = form.currency
        date = form.date
        lines = form.lines
        scanMismatch = (scanResult.draft.sum_mismatch_minor ?: 0L) != 0L
        focusLine = null
        // The review: the items next to the photo.
        itemsOpen = form.lines.isNotEmpty()
    }
    val photo = scanning?.state?.photo
    val mismatch = Receipts.mismatch(scanMismatch, parsedLines.valid, parseAmount(amount, currency))

    // People the entry mentions who aren't in the cached member list keep their place.
    val people = s.memberIds + split.filter { it !in s.memberIds } + listOfNotNull(paidBy).filter { it !in s.memberIds }
    val unknown = stringResource(R.string.someone)
    fun label(id: String) = s.name(id) ?: unknown

    EntryDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (row == null) R.string.expense_new else R.string.expense_edit),
        confirmButton = {
            val code = currency.trim().uppercase()
            val parsed = parseAmount(amount, currency)
            val payer = paidBy
            TextButton(
                enabled = description.isNotBlank() && parsed != null && payer != null && split.isNotEmpty() && parsedLines.invalid.isEmpty(),
                onClick = {
                    onSave(
                        TaskyRepository.ExpenseInput(
                            description = description, amountMinor = parsed!!, currency = code, date = date,
                            paidBy = payer!!, splitAmong = split, category = category, note = note, lines = parsedLines.valid,
                        ),
                        baseLines,
                    )
                },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            Row {
                if (row != null) TextButton(onClick = { onDelete(row) }) { Text(stringResource(R.string.action_delete)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    ) {
        if (scanning != null && scanning.availability != ScanAvailability.Hidden) ScanPanel(scanning)
        TextLine(description, { description = it.take(200) }, R.string.expense_description)
        MoneyFields(amount, { amount = it }, currency, { currency = it })
        DateButton(date) { date = it }
        if (people.size > 1 || paidBy == null) {
            Picker(R.string.expense_paid_by, people.map<String, Pair<String?, String>> { it to label(it) }, paidBy, { paidBy = it })
        }
        if (people.size > 1) {
            Text(
                stringResource(if (itemized) R.string.expense_split_rest else R.string.expense_split),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 4.dp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = split.toSet() == s.memberIds.toSet(),
                    onClick = { split = s.memberIds },
                    label = { Text(stringResource(R.string.expense_split_everyone)) },
                )
                people.forEach { id ->
                    FilterChip(
                        selected = id in split,
                        onClick = { split = if (id in split) split - id else split + id },
                        label = { Text(label(id)) },
                    )
                }
            }
            val total = parseAmount(amount, currency)
            // Itemized: what the items leave, nothing to show when they cover the whole amount.
            SplitHint(total?.let { Expenses.remainder(it, parsedLines.valid) }?.takeUnless { itemized && it == 0L }, currency, split)
        }
        if (mismatch != null && Money.isValidCode(currency.trim().uppercase())) MismatchWarning(mismatch, currency.trim().uppercase())
        // Settlements are edited in PaymentEditor, so they can't be itemized.
        if (itemized) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.expense_items_title), style = MaterialTheme.typography.titleSmall)
                    val code = currency.trim().uppercase()
                    Text(
                        pluralStringResource(R.plurals.expense_items_count, parsedLines.valid.size, parsedLines.valid.size) +
                            if (Money.isValidCode(code)) ", " + Money.format(parsedLines.valid.sumOf { it.amountMinor }, code) else "",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TextButton(onClick = { itemsOpen = true }) { Text(stringResource(R.string.expense_items_edit)) }
            }
            if (parsedLines.invalid.isNotEmpty()) {
                Text(stringResource(R.string.expense_items_invalid), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            ItemsSummary(s, currency.trim().uppercase(), parseAmount(amount, currency), split, parsedLines.valid)
        } else {
            OutlinedButton(
                onClick = {
                    // The first item is shared by the expense's people, in household order.
                    val line = newLineDraft((s.memberIds.filter { it in split } + split.filter { it !in s.memberIds }).ifEmpty { s.memberIds })
                    lines = listOf(line)
                    focusLine = line.key
                    itemsOpen = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.AutoMirrored.Filled.ReceiptLong, null, Modifier.padding(end = 8.dp))
                Text(stringResource(R.string.expense_itemize))
            }
        }
        SuggestionField(category, { category = it.take(64) }, R.string.field_category, s.categories)
        TextLine(note, { note = it.take(1000) }, R.string.field_note)
    }
    if (itemsOpen) {
        ItemsEditor(
            s, lines, { lines = it }, currency, parseAmount(amount, currency), split, focusLine,
            onDone = {
                // Lines with nothing typed are dropped; none left is an equal split again.
                lines = lines.filterNot { it.isBlank }
                focusLine = null
                itemsOpen = false
            },
            photo = photo,
            mismatch = mismatch,
        )
    }
}

@Composable
private fun ItemsMarker(count: Int) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(start = 8.dp),
    ) {
        Icon(Icons.AutoMirrored.Filled.ReceiptLong, null, Modifier.padding(end = 2.dp).size(14.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            pluralStringResource(R.plurals.expense_items_count, count, count),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
    }
}

@Composable
private fun SplitHint(amountMinor: Long?, currency: String, split: List<String>) {
    val text = when {
        split.isEmpty() -> stringResource(R.string.expense_split_error)
        amountMinor == null || split.size < 2 -> return
        else -> {
            val shares = Expenses.shares(amountMinor, split).values
            val lo = Money.format(shares.min(), currency)
            val hi = Money.format(shares.max(), currency)
            if (lo == hi) stringResource(R.string.expense_split_each, lo) else stringResource(R.string.expense_split_range, lo, hi)
        }
    }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (split.isEmpty()) MaterialTheme.colorScheme.error else LocalContentColor.current.copy(alpha = 0.72f),
    )
}

@Composable
private fun PaymentEditor(
    s: ExpensesState,
    row: ExpenseRow?,
    suggested: Transfer?,
    onDismiss: () -> Unit,
    onSave: (from: String, to: String, amountMinor: Long, currency: String, date: String) -> Unit,
    onDelete: (ExpenseRow) -> Unit,
) {
    val me = s.myUserId ?: s.memberIds.firstOrNull()
    var from by rememberSaveable { mutableStateOf(row?.paidBy ?: suggested?.from ?: me) }
    var to by rememberSaveable { mutableStateOf(row?.participants?.firstOrNull() ?: suggested?.to ?: s.memberIds.firstOrNull { it != me }) }
    var currency by rememberSaveable { mutableStateOf(row?.currency ?: suggested?.currency ?: s.defaultCurrency) }
    var amount by rememberSaveable {
        mutableStateOf(
            (row?.let { it.amountMinor to it.currency } ?: suggested?.let { it.amountMinor to it.currency })
                ?.let { (minor, cur) -> Money.toInput(minor, cur) }.orEmpty(),
        )
    }
    var date by rememberSaveable { mutableStateOf(row?.date ?: LocalDate.now().toString()) }
    val unknown = stringResource(R.string.someone)
    val people = (s.memberIds + listOfNotNull(from, to)).distinct().map<String, Pair<String?, String>> { it to (s.name(it) ?: unknown) }

    EntryDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (row == null) R.string.settlement_new else R.string.settlement_edit),
        confirmButton = {
            val code = currency.trim().uppercase()
            val parsed = parseAmount(amount, currency)
            val payer = from
            val recipient = to
            TextButton(
                enabled = parsed != null && payer != null && recipient != null && payer != recipient,
                onClick = { onSave(payer!!, recipient!!, parsed!!, code, date) },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            Row {
                if (row != null) TextButton(onClick = { onDelete(row) }) { Text(stringResource(R.string.action_delete)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    ) {
        Text(stringResource(R.string.settlement_help), style = MaterialTheme.typography.bodySmall)
        Picker(R.string.settlement_from, people, from, { from = it })
        Picker(R.string.settlement_to, people.filter { it.first != from }, to, { to = it })
        MoneyFields(amount, { amount = it }, currency, { currency = it })
        DateButton(date) { date = it }
    }
}

@Composable
private fun SettleUpDialog(s: ExpensesState, onDismiss: () -> Unit, onPick: (Transfer?) -> Unit) {
    val unknown = stringResource(R.string.someone)
    val transfers = s.balances.flatMap { it.transfers }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settle_up)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.settle_up_help), style = MaterialTheme.typography.bodySmall)
                transfers.forEach { t ->
                    ListItem(
                        modifier = Modifier.clickable { onPick(t) },
                        headlineContent = {
                            Text(stringResource(R.string.settle_up_transfer, s.name(t.from) ?: unknown, s.name(t.to) ?: unknown))
                        },
                        trailingContent = { Text(Money.format(t.amountMinor, t.currency), style = MaterialTheme.typography.bodyLarge) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(null) }) { Text(stringResource(R.string.settle_up_other)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

/** What the expense editor needs for receipt scanning. */
internal class ScanControls(
    val state: ReceiptScanState,
    val availability: ScanAvailability,
    val onScan: () -> Unit,
    val onCancel: () -> Unit,
    /** The user owns the household and can fix its setup (error messages say so). */
    val owner: Boolean,
)

/**
 * The top of a new expense: "Scan receipt", then the scan's progress (the fields stay editable), its
 * error with "Scan again", or a reminder to compare the items with the photo.
 */
@Composable
private fun ScanPanel(scan: ScanControls) {
    val state = scan.state
    val phase = state.phase
    val ready = scan.availability == ScanAvailability.Ready
    val muted = LocalContentColor.current.copy(alpha = 0.72f)
    when {
        state.busy -> Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (phase is ScanPhase.Uploading) {
                    CircularProgressIndicator(progress = { phase.fraction }, modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
                } else {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        when (phase) {
                            is ScanPhase.Uploading -> stringResource(R.string.scan_uploading, (phase.fraction * 100).toInt())
                            is ScanPhase.Reading -> stringResource(R.string.scan_reading, phase.seconds)
                            else -> stringResource(R.string.scan_preparing)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(stringResource(R.string.scan_reading_help), style = MaterialTheme.typography.bodySmall, color = muted)
                }
                TextButton(onClick = scan.onCancel) { Text(stringResource(R.string.scan_cancel)) }
            }
        }
        phase is ScanPhase.Failed -> Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(LocalResources.current.receiptErrorMessage(phase.error, ReceiptContext.Scan, scan.owner), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(if (state.photo != null) R.string.scan_failed_hint_photo else R.string.scan_failed_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
                ScanButton(R.string.scan_again, ready, scan.onScan)
                if (!ready) Text(stringResource(R.string.scan_offline), style = MaterialTheme.typography.bodySmall)
            }
        }
        state.photo == null -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ScanButton(R.string.scan_receipt, ready, scan.onScan)
            Text(
                stringResource(if (ready) R.string.scan_receipt_help else R.string.scan_offline),
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        }
        else -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.scan_compare), style = MaterialTheme.typography.bodySmall, color = muted)
            ScanButton(R.string.scan_another, ready, scan.onScan)
            if (!ready) Text(stringResource(R.string.scan_offline), style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
}

@Composable
private fun ScanButton(label: Int, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.DocumentScanner, null, Modifier.padding(end = 8.dp))
        Text(stringResource(label))
    }
}
