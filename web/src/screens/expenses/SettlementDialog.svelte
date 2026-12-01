<script lang="ts">
  import { app } from '../../lib/app.svelte';
  import Dialog from '../../lib/components/Dialog.svelte';
  import { dialogs } from '../../lib/dialogs.svelte';
  import { today } from '../../lib/domain/dates';
  import { isValidCurrency, moneyToInput, parseMoney, type Transfer } from '../../lib/domain/expenses';
  import type { ExpenseRow } from '../../lib/domain/rows';

  /** Money paid back between two people. It doesn't count as spending. */
  let {
    existing,
    transfer,
    defaultCurrency,
    onclose,
  }: { existing?: ExpenseRow; transfer?: Transfer; defaultCurrency: string; onclose: () => void } = $props();

  const others = app.members.filter((m) => m.user_id !== app.me);
  let from = $state(existing?.paid_by ?? transfer?.from ?? app.me ?? '');
  let to = $state(existing?.split_among[0] ?? transfer?.to ?? others[0]?.user_id ?? '');
  let currency = $state(existing?.currency ?? transfer?.currency ?? defaultCurrency);
  let amount = $state(
    existing ? moneyToInput(existing.amount_minor, existing.currency) : transfer ? moneyToInput(transfer.amountMinor, transfer.currency) : '',
  );
  let date = $state(existing?.date ?? today());

  const code = $derived(currency.trim().toUpperCase());
  const minor = $derived(isValidCurrency(code) ? parseMoney(amount, code) : undefined);
  const valid = $derived(minor !== undefined && from !== '' && to !== '' && from !== to && /^\d{4}-\d{2}-\d{2}$/.test(date));

  function save() {
    if (!valid || minor === undefined) return;
    if (existing) {
      app.repo.updateExpense(existing, {
        description: existing.description,
        amountMinor: minor,
        currency: code,
        date,
        paidBy: from,
        splitAmong: [to],
      });
    } else {
      app.repo.recordSettlement(from, to, minor, code, date);
    }
    onclose();
  }

  async function remove() {
    if (!existing) return;
    if (await dialogs.confirm({ title: 'Delete this payment?', text: 'It’s removed for everyone, and balances are worked out again.' })) {
      app.repo.deleteExpense(existing.id);
      onclose();
    }
  }
</script>

<Dialog title={existing ? 'Edit payment' : 'Record a payment'} {onclose} onsubmit={save}>
  <p class="help">Money paid back between two people. It doesn’t count as spending.</p>
  <div class="pair">
    <label class="field">
      From
      <select bind:value={from}>{#each app.members as m (m.user_id)}<option value={m.user_id}>{m.display_name}</option>{/each}</select>
    </label>
    <label class="field">
      To
      <select bind:value={to}>{#each app.members as m (m.user_id)}<option value={m.user_id}>{m.display_name}</option>{/each}</select>
    </label>
  </div>
  {#if from === to}<p class="error-text">Choose two different people.</p>{/if}
  <div class="trio">
    <!-- svelte-ignore a11y_autofocus -->
    <label class="field">Amount<input bind:value={amount} inputmode="decimal" autofocus aria-invalid={amount !== '' && minor === undefined} /></label>
    <label class="field">Currency<input bind:value={currency} maxlength="3" style="text-transform: uppercase" /></label>
    <label class="field">Date<input type="date" bind:value={date} /></label>
  </div>
  {#snippet actions()}
    {#if existing}<button type="button" class="btn danger" onclick={remove}>Delete</button><span style="flex: 1"></span>{/if}
    <button type="button" class="btn" onclick={onclose}>Cancel</button>
    <button type="submit" class="btn filled" disabled={!valid}>Save</button>
  {/snippet}
</Dialog>

<style>
  .pair {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 0.6rem;
  }
  .trio {
    display: grid;
    grid-template-columns: 1.2fr 0.7fr 1.3fr;
    gap: 0.6rem;
  }
</style>
