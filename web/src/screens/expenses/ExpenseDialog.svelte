<script lang="ts">
  import { tick, untrack } from 'svelte';
  import { app, errorMessage } from '../../lib/app.svelte';
  import Dialog from '../../lib/components/Dialog.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import { dialogs } from '../../lib/dialogs.svelte';
  import { today } from '../../lib/domain/dates';
  import {
    formatMoney,
    isBlankLine,
    isSettlement,
    isValidCurrency,
    lineDraft,
    moneyToInput,
    parseLine,
    parseMoney,
    remainder,
    shares,
    type LineDraft,
    type LineInput,
  } from '../../lib/domain/expenses';
  import { mismatchWarning, receiptErrorMessage, receiptForm, resizeReceipt } from '../../lib/domain/receipts';
  import { newKey } from '../../lib/domain/recipe';
  import type { ExpenseRow } from '../../lib/domain/rows';
  import ExpenseItemsEditor from './ExpenseItemsEditor.svelte';
  import ReceiptPhoto from './ReceiptPhoto.svelte';

  let {
    expense,
    defaultCurrency,
    categories,
    scan,
    onclose,
  }: {
    expense?: ExpenseRow;
    defaultCurrency: string;
    categories: string[];
    /** A receipt photo to scan as the dialog opens (from "Scan receipt" on the expenses page). */
    scan?: File;
    onclose: () => void;
  } = $props();

  const id = $props.id();
  const memberIds = app.members.map((m) => m.user_id);
  let description = $state(expense?.description ?? '');
  let currency = $state(expense?.currency ?? defaultCurrency);
  let amount = $state(expense ? moneyToInput(expense.amount_minor, expense.currency) : '');
  let date = $state(expense?.date ?? today());
  let paidBy = $state(expense?.paid_by ?? app.me ?? memberIds[0] ?? '');
  let split = $state(new Set(expense?.split_among ?? memberIds));
  let category = $state(expense?.category ?? '');
  let note = $state(expense?.note ?? '');
  /** Settlements can't be itemized. */
  const canItemize = !expense || !isSettlement(expense);
  /** The lines as the dialog opened, so saving sends only what was changed here. */
  const baseLines = expense && canItemize ? app.db.linesOf(expense.id) : [];
  let lines = $state<LineDraft[]>(baseLines.map((l) => lineDraft(newKey(), l, expense!.currency)));
  let body = $state<HTMLElement>();

  // ---------- receipt scanning ----------
  /** New expenses can be filled in from a receipt photo, if the household has it set up. */
  const canScan = $derived(!expense && canItemize && app.household?.receipt_scanning === true);
  let fileInput = $state<HTMLInputElement>();
  /** The photo being scanned or reviewed; only in memory, and gone when the dialog closes. */
  let photoUrl = $state<string | undefined>(undefined);
  let scanning = $state(false);
  let scanSeconds = $state(0);
  let scanError = $state('');
  /** The scan's lines didn't add up to its total: warn until they do. */
  let scanMismatch = $state(false);
  let scanAbort: AbortController | undefined;
  let shownUrl: string | undefined; // not reactive: for the cleanup below

  function showPhoto(blob: Blob | undefined) {
    if (shownUrl) URL.revokeObjectURL(shownUrl);
    shownUrl = blob ? URL.createObjectURL(blob) : undefined;
    photoUrl = shownUrl;
  }

  // Closing the dialog (saved or not) cancels a running scan and throws the photo away.
  $effect(() => () => {
    scanAbort?.abort();
    showPhoto(undefined);
  });

  async function scanReceipt(file: File) {
    scanAbort?.abort();
    const abort = (scanAbort = new AbortController());
    scanError = '';
    scanning = true;
    scanSeconds = 0;
    const started = Date.now();
    const timer = setInterval(() => (scanSeconds = Math.round((Date.now() - started) / 1000)), 1000);
    try {
      const photo = await resizeReceipt(file);
      if (abort.signal.aborted) return;
      showPhoto(photo);
      const draft = await app.parseReceipt(photo, abort.signal);
      if (abort.signal.aborted) return;
      const form = receiptForm(draft, splitAmong.length ? splitAmong : memberIds, today());
      if (!description.trim()) description = form.description;
      amount = form.amount;
      currency = form.currency;
      date = form.date;
      lines = form.lines;
      scanMismatch = (draft.sum_mismatch_minor ?? 0) !== 0;
    } catch (e) {
      if (abort.signal.aborted) return;
      scanError = receiptErrorMessage(e, 'scan', app.isOwner) ?? errorMessage(e);
    } finally {
      clearInterval(timer);
      if (scanAbort === abort) {
        scanning = false;
        scanAbort = undefined;
      }
    }
  }

  function cancelScan() {
    scanAbort?.abort();
    scanAbort = undefined;
    scanning = false;
  }

  function photoChosen(e: Event & { currentTarget: HTMLInputElement }) {
    const file = e.currentTarget.files?.[0];
    e.currentTarget.value = ''; // the same photo can be chosen again
    if (file) void scanReceipt(file);
  }

  // A photo chosen on the expenses page.
  $effect(() => {
    if (scan) untrack(() => scanReceipt(scan));
  });

  const code = $derived(currency.trim().toUpperCase());
  const currencyOk = $derived(isValidCurrency(code));
  const minor = $derived(currencyOk ? parseMoney(amount, code) : undefined);
  const amountError = $derived(amount.trim() !== '' && minor === undefined);
  const everyone = $derived(memberIds.length > 0 && memberIds.every((m) => split.has(m)));
  const splitAmong = $derived(memberIds.filter((m) => split.has(m)).concat([...split].filter((u) => !memberIds.includes(u))));
  /** Typed lines, blank ones left out; invalid ones are undefined. */
  const parsedLines = $derived(lines.filter((l) => !isBlankLine(l)).map((l) => [l.key, currencyOk ? parseLine(l, code) : undefined] as const));
  const validLines = $derived(parsedLines.flatMap(([, l]) => (l ? [l] : [])) as LineInput[]);
  const invalidLines = $derived(new Set(parsedLines.filter(([, l]) => !l).map(([k]) => k)));
  const itemized = $derived(lines.length > 0);
  /** What the people below share: the whole amount, or what the items leave. */
  const shared = $derived(minor === undefined ? undefined : remainder(minor, validLines.map((l) => ({ amount_minor: l.amountMinor, split_among: l.splitAmong }))));
  /** Items minus total while a scan's mismatch isn't fixed. */
  const mismatch = $derived(scanMismatch && minor !== undefined ? mismatchWarning(validLines.reduce((s, l) => s + l.amountMinor, 0) - minor, code) : undefined);
  const perPerson = $derived.by(() => {
    if (!shared || split.size === 0) return '';
    const values = [...shares(shared, [...split]).values()];
    const lo = Math.min(...values);
    const hi = Math.max(...values);
    return lo === hi ? `${formatMoney(lo, code)} each` : `${formatMoney(lo, code)}–${formatMoney(hi, code)} each`;
  });
  const valid = $derived(
    description.trim() !== '' &&
      minor !== undefined &&
      currencyOk &&
      /^\d{4}-\d{2}-\d{2}$/.test(date) &&
      paidBy !== '' &&
      split.size > 0 &&
      invalidLines.size === 0,
  );

  async function itemize() {
    const key = newKey();
    lines = [{ key, name: '', amount: '', split: splitAmong.length ? splitAmong : [...memberIds] }];
    await tick();
    body?.querySelector<HTMLInputElement>(`input[data-key="${key}"]`)?.focus();
  }

  function toggle(user: string) {
    const next = new Set(split);
    if (next.has(user)) next.delete(user);
    else next.add(user);
    split = next;
  }

  function save() {
    if (!valid || minor === undefined) return;
    const input = {
      description,
      amountMinor: minor,
      currency: code,
      date,
      paidBy,
      splitAmong,
      category,
      note,
      lines: canItemize ? validLines : undefined,
    };
    if (expense) app.repo.updateExpense(expense, input, baseLines);
    else app.repo.createExpense(input);
    onclose();
  }

  function remove() {
    if (!expense) return;
    app.offerUndo(`Deleted “${expense.description}”`, app.repo.deleteExpense(expense.id));
    onclose();
  }
</script>

<Dialog title={expense ? 'Edit expense' : 'Add expense'} {onclose} onsubmit={save} wide={itemized} xwide={photoUrl !== undefined}>
  <div class="layout" class:with-photo={photoUrl}>
    {#if photoUrl}<aside class="photo"><ReceiptPhoto src={photoUrl} /></aside>{/if}
    <div class="fields">
      {#if canScan}
        <input bind:this={fileInput} type="file" accept="image/*" capture="environment" hidden onchange={photoChosen} />
        {#if scanning}
          <div class="scan busy" role="status">
            <span class="spinner"></span>
            <span class="grow">Reading the receipt… {scanSeconds > 0 ? `${scanSeconds} s` : ''}<br /><span class="muted small">This usually takes 5–30 seconds.</span></span>
            <button type="button" class="btn" onclick={cancelScan}>Cancel scan</button>
          </div>
        {:else if scanError}
          <div class="scan failed" role="alert">
            <p class="grow">{scanError}<br /><span class="small">Enter the expense by hand{photoUrl ? ', reading from the photo' : ''}, or scan again.</span></p>
            <button type="button" class="btn outlined" onclick={() => fileInput?.click()}><Icon name="image" size={18} /> Scan again</button>
          </div>
        {:else if !photoUrl}
          <div class="scan">
            <button type="button" class="btn outlined" onclick={() => fileInput?.click()}><Icon name="image" size={18} /> Scan receipt</button>
            <span class="help">Fill in the expense and its items from a photo of the receipt.</span>
          </div>
        {:else}
          <div class="scan">
            <span class="help grow">Compare each item with the photo before saving.</span>
            <button type="button" class="btn" onclick={() => fileInput?.click()}><Icon name="image" size={18} /> Scan another photo</button>
          </div>
        {/if}
      {/if}
      <!-- svelte-ignore a11y_autofocus -->
      <label class="field">What for<input bind:value={description} maxlength="200" autofocus /></label>
      <div class="trio">
        <label class="field">Amount<input bind:value={amount} inputmode="decimal" aria-invalid={amountError} placeholder="0.00" /></label>
        <label class="field">Currency<input bind:value={currency} maxlength="3" aria-invalid={!currencyOk} style="text-transform: uppercase" /></label>
        <label class="field">Date<input type="date" bind:value={date} /></label>
      </div>
      <label class="field">
        Paid by
        <select bind:value={paidBy}>
          {#each app.members as m (m.user_id)}<option value={m.user_id}>{m.display_name}</option>{/each}
        </select>
      </label>
      <fieldset>
        <legend>{itemized ? 'The rest shared by' : 'Shared by'} {#if perPerson}<span class="muted">· {perPerson}</span>{/if}</legend>
        <label class="check"><input type="checkbox" checked={everyone} onchange={() => (split = everyone ? new Set() : new Set(memberIds))} /> Everyone</label>
        {#each app.members as m (m.user_id)}
          <label class="check"><input type="checkbox" checked={split.has(m.user_id)} onchange={() => toggle(m.user_id)} /> {m.display_name}</label>
        {/each}
        {#if split.size === 0}<p class="error-text">Choose at least one person.</p>{/if}
      </fieldset>
      <label class="field">
        Category
        <input bind:value={category} list="{id}-categories" maxlength="64" placeholder="e.g. Groceries" />
      </label>
      <datalist id="{id}-categories">{#each categories as c (c)}<option value={c}></option>{/each}</datalist>
      <label class="field">Note<input bind:value={note} maxlength="1000" /></label>
      {#if mismatch}<p class="mismatch" role="status"><strong>Check the items.</strong> {mismatch}</p>{/if}
      {#if canItemize}
        <div bind:this={body}>
          {#if itemized}
            <ExpenseItemsEditor bind:lines valid={validLines} invalid={invalidLines} currency={code} amountMinor={minor} split={splitAmong} />
          {:else}
            <button type="button" class="btn outlined" onclick={itemize}><Icon name="list" size={18} /> Itemize</button>
            <p class="help">Split a receipt item by item: each item is shared by its own people, the rest by the people above.</p>
          {/if}
        </div>
      {/if}
    </div>
  </div>
  {#snippet actions()}
    {#if expense}<button type="button" class="btn danger" onclick={remove}>Delete</button><span style="flex: 1"></span>{/if}
    <button type="button" class="btn" onclick={onclose}>Cancel</button>
    <button type="submit" class="btn filled" disabled={!valid}>Save</button>
  {/snippet}
</Dialog>

<style>
  .layout,
  .fields {
    display: grid;
    gap: 0.85rem;
    min-width: 0;
  }
  .layout.with-photo {
    grid-template-columns: minmax(0, 0.9fr) minmax(0, 1.5fr);
    align-items: start;
    gap: 1.25rem;
  }
  .photo {
    position: sticky;
    top: 0;
    height: calc(100vh - 12rem);
    min-height: 20rem;
  }
  @media (max-width: 52rem) {
    .layout.with-photo {
      grid-template-columns: minmax(0, 1fr);
    }
    .photo {
      position: static;
      height: 45vh;
      min-height: 14rem;
    }
  }
  .scan {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 0.5rem 0.75rem;
  }
  .scan.busy,
  .scan.failed {
    padding: 0.75rem 1rem;
    border-radius: var(--radius);
    background: var(--surface-2);
  }
  .scan.failed {
    background: var(--error-soft);
    color: var(--error);
  }
  .scan p {
    margin: 0;
  }
  .mismatch {
    margin: 0;
    padding: 0.75rem 1rem;
    border-radius: var(--radius);
    border-left: 4px solid var(--error);
    background: var(--error-soft);
    color: var(--text);
  }
  .trio {
    display: grid;
    grid-template-columns: 1.2fr 0.7fr 1.3fr;
    gap: 0.6rem;
  }
  fieldset {
    border: 0;
    margin: 0;
    padding: 0;
    display: flex;
    flex-wrap: wrap;
    gap: 0.4rem 1.2rem;
  }
  legend {
    font-size: 0.85rem;
    color: var(--muted);
    font-weight: 550;
    margin-bottom: 0.4rem;
  }
  .check {
    display: flex;
    gap: 0.4rem;
    align-items: center;
    cursor: pointer;
  }
  fieldset .error-text {
    width: 100%;
  }
</style>
