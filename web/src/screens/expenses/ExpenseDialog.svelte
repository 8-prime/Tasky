<script lang="ts">
  import { app } from '../../lib/app.svelte';
  import Dialog from '../../lib/components/Dialog.svelte';
  import { dialogs } from '../../lib/dialogs.svelte';
  import { today } from '../../lib/domain/dates';
  import { formatMoney, isValidCurrency, moneyToInput, parseMoney, shares } from '../../lib/domain/expenses';
  import type { ExpenseRow } from '../../lib/domain/rows';

  let {
    expense,
    defaultCurrency,
    categories,
    onclose,
  }: { expense?: ExpenseRow; defaultCurrency: string; categories: string[]; onclose: () => void } = $props();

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

  const code = $derived(currency.trim().toUpperCase());
  const currencyOk = $derived(isValidCurrency(code));
  const minor = $derived(currencyOk ? parseMoney(amount, code) : undefined);
  const amountError = $derived(amount.trim() !== '' && minor === undefined);
  const everyone = $derived(memberIds.length > 0 && memberIds.every((m) => split.has(m)));
  const perPerson = $derived.by(() => {
    if (!minor || split.size === 0) return '';
    const values = [...shares(minor, [...split]).values()];
    const lo = Math.min(...values);
    const hi = Math.max(...values);
    return lo === hi ? `${formatMoney(lo, code)} each` : `${formatMoney(lo, code)}–${formatMoney(hi, code)} each`;
  });
  const valid = $derived(description.trim() !== '' && minor !== undefined && currencyOk && /^\d{4}-\d{2}-\d{2}$/.test(date) && paidBy !== '' && split.size > 0);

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
      splitAmong: memberIds.filter((m) => split.has(m)).concat([...split].filter((u) => !memberIds.includes(u))),
      category,
      note,
    };
    if (expense) app.repo.updateExpense(expense, input);
    else app.repo.createExpense(input);
    onclose();
  }

  async function remove() {
    if (!expense) return;
    if (await dialogs.confirm({ title: `Delete “${expense.description}”?`, text: 'It’s removed for everyone, and balances are worked out again.' })) {
      app.repo.deleteExpense(expense.id);
      onclose();
    }
  }
</script>

<Dialog title={expense ? 'Edit expense' : 'Add expense'} {onclose} onsubmit={save}>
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
    <legend>Shared by {#if perPerson}<span class="muted">· {perPerson}</span>{/if}</legend>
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
  {#snippet actions()}
    {#if expense}<button type="button" class="btn danger" onclick={remove}>Delete</button><span style="flex: 1"></span>{/if}
    <button type="button" class="btn" onclick={onclose}>Cancel</button>
    <button type="submit" class="btn filled" disabled={!valid}>Save</button>
  {/snippet}
</Dialog>

<style>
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
