<script lang="ts">
  import { app } from '../lib/app.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import { formatDay, formatMonth } from '../lib/domain/dates';
  import {
    balances as computeBalances,
    expenseShares,
    formatAllMoney,
    formatMoney,
    isSettlement,
    localCurrency,
    settleUp,
    shareOf,
    spent,
    type Transfer,
  } from '../lib/domain/expenses';
  import type { ExpenseLineRow, ExpenseRow } from '../lib/domain/rows';
  import ExpenseDialog from './expenses/ExpenseDialog.svelte';
  import SettlementDialog from './expenses/SettlementDialog.svelte';

  const expenses = $derived(app.db.expenses);
  const linesOf = $derived(app.db.linesOf);
  const memberIds = $derived(app.members.map((m) => m.user_id));
  const defaultCurrency = $derived(expenses[0]?.currency ?? localCurrency());
  const categories = $derived.by(() => {
    const counts = new Map<string, number>();
    for (const e of expenses) {
      const c = e.category?.trim();
      if (c) counts.set(c, (counts.get(c) ?? 0) + 1);
    }
    return [...counts].sort((a, b) => b[1] - a[1] || a[0].toLowerCase().localeCompare(b[0].toLowerCase())).map(([c]) => c);
  });

  const balances = $derived(
    [...computeBalances(expenses, linesOf)]
      .sort(([a], [b]) => a.localeCompare(b))
      .map(([currency, book]) => {
        // Everyone in the household, plus anyone the entries mention who isn't a member any more.
        const people = [...memberIds, ...[...book.keys()].filter((k) => !memberIds.includes(k))];
        return { currency, people: people.map((p) => [p, book.get(p) ?? 0] as const), transfers: settleUp(book, currency) };
      }),
  );

  const months = $derived.by(() => {
    const out: Array<{ month: string; items: ExpenseRow[] }> = [];
    for (const e of expenses) {
      const month = e.date.slice(0, 7);
      const last = out.at(-1);
      if (last?.month === month) last.items.push(e);
      else out.push({ month, items: [e] });
    }
    return out;
  });

  let editing = $state<ExpenseRow | 'new' | undefined>(undefined);
  /** A receipt photo for the new expense, chosen with "Scan receipt". */
  let scanFile = $state<File | undefined>(undefined);
  let scanInput = $state<HTMLInputElement>();

  function photoChosen(e: Event & { currentTarget: HTMLInputElement }) {
    const file = e.currentTarget.files?.[0];
    e.currentTarget.value = '';
    if (!file) return;
    scanFile = file;
    editing = 'new';
  }
  let settling = $state<{ existing?: ExpenseRow; transfer?: Transfer } | undefined>(undefined);

  function open(e: ExpenseRow) {
    if (isSettlement(e)) settling = { existing: e };
    else editing = e;
  }

  /** What each person owes for an itemized expense: `Alex €19.26 · Sam €23.24` (zero shares left out). */
  function perPerson(e: ExpenseRow, lines: ExpenseLineRow[]): string {
    const order = (u: string) => (memberIds.includes(u) ? memberIds.indexOf(u) : memberIds.length);
    return [...expenseShares(e, lines)]
      .filter(([, v]) => v !== 0)
      .sort(([a], [b]) => order(a) - order(b))
      .map(([u, v]) => `${app.name(u)} ${formatMoney(v, e.currency)}`)
      .join(' · ');
  }

  function summary(e: ExpenseRow): string {
    const payer = app.name(e.paid_by);
    if (isSettlement(e)) return `${payer} paid ${app.name(e.split_among[0])}`;
    if (linesOf(e.id).length > 0) return `${payer} paid`;
    const everyone = memberIds.length > 0 && memberIds.every((m) => e.split_among.includes(m)) && e.split_among.length === memberIds.length;
    if (everyone) return `${payer} paid, shared by everyone`;
    if (e.split_among.length === 1) return `${payer} paid for ${app.name(e.split_among[0])}`;
    return `${payer} paid, shared by ${e.split_among.map((u) => app.name(u)).join(', ')}`;
  }
</script>

<div class="page">
  <div class="page-header">
    <h1>Expenses</h1>
    <button class="btn outlined" type="button" onclick={() => (settling = {})}><Icon name="swap" size={18} /> Record a payment</button>
    {#if app.household?.receipt_scanning}
      <input bind:this={scanInput} type="file" accept="image/*" capture="environment" hidden onchange={photoChosen} />
      <button class="btn outlined" type="button" onclick={() => scanInput?.click()}><Icon name="image" size={18} /> Scan receipt</button>
    {/if}
    <button class="btn filled" type="button" onclick={() => (editing = 'new')}><Icon name="plus" size={18} /> Add expense</button>
  </div>

  {#if expenses.length === 0}
    <p class="empty">No expenses yet. Add what you spend for the household, and Tasky works out who owes whom.</p>
  {:else}
    <div class="columns">
      <div class="balances">
        {#each balances as b (b.currency)}
          <section class="card">
            <h2>{balances.length > 1 ? `Balances in ${b.currency}` : 'Balances'}</h2>
            <ul>
              {#each b.people as [user, amount] (user)}
                <li>
                  <span class="grow">{app.name(user)}{user === app.me ? ' (you)' : ''}</span>
                  {#if amount > 0}
                    <span class="gets">gets back {formatMoney(amount, b.currency)}</span>
                  {:else if amount < 0}
                    <span class="owes">owes {formatMoney(-amount, b.currency)}</span>
                  {:else}
                    <span class="muted">settled up</span>
                  {/if}
                </li>
              {/each}
            </ul>
            {#if b.transfers.length === 0}
              <p class="muted small">Everyone is settled up.</p>
            {:else}
              <h3>Settle up</h3>
              <p class="help">These payments clear every balance. Record one once the money has changed hands.</p>
              <ul>
                {#each b.transfers as t (t.from + t.to)}
                  <li>
                    <span class="grow">{app.name(t.from)} pays {app.name(t.to)} <strong>{formatMoney(t.amountMinor, t.currency)}</strong></span>
                    <button class="btn" type="button" onclick={() => (settling = { transfer: t })}>Record</button>
                  </li>
                {/each}
              </ul>
            {/if}
          </section>
        {/each}
      </div>

      <div class="months">
        {#each months as m (m.month)}
          {@const mine = app.me ? shareOf(app.me, m.items, linesOf) : new Map()}
          <section>
            <div class="month-head">
              <h2>{formatMonth(m.month)}</h2>
              <span class="muted small">
                Spent {formatAllMoney(spent(m.items)) || formatMoney(0, defaultCurrency)}
                {#if mine.size > 0}· Your share {formatAllMoney(mine)}{/if}
              </span>
            </div>
            <ul class="card">
              {#each m.items as e (e.id)}
                {@const settlement = isSettlement(e)}
                {@const lines = linesOf(e.id)}
                {@const myShare = app.me && !settlement ? expenseShares(e, lines).get(app.me) : undefined}
                <li>
                  <button class="expense" type="button" onclick={() => open(e)}>
                    <span class="date muted small">{formatDay(e.date, { day: 'numeric', month: 'short' })}</span>
                    <span class="grow text">
                      <span class="desc">
                        {#if settlement}<Icon name="swap" size={14} />{/if}
                        {settlement ? summary(e) : e.description}
                        {#if e.category}<span class="chip">{e.category}</span>{/if}
                        {#if lines.length > 0}<span class="chip" title="Itemized"><Icon name="list" size={12} /> {lines.length} {lines.length === 1 ? 'item' : 'items'}</span>{/if}
                      </span>
                      {#if !settlement}<span class="muted small">{summary(e)}</span>{/if}
                      {#if lines.length > 0}<span class="muted small">{perPerson(e, lines)}</span>{/if}
                    </span>
                    <span class="money">
                      <strong class:muted={settlement}>{formatMoney(e.amount_minor, e.currency)}</strong>
                      {#if myShare}<span class="muted small">You: {formatMoney(myShare, e.currency)}</span>{/if}
                    </span>
                  </button>
                </li>
              {/each}
            </ul>
          </section>
        {/each}
      </div>
    </div>
  {/if}
</div>

{#if editing}
  <ExpenseDialog
    expense={editing === 'new' ? undefined : editing}
    {defaultCurrency}
    {categories}
    scan={editing === 'new' ? scanFile : undefined}
    onclose={() => ((editing = undefined), (scanFile = undefined))}
  />
{/if}
{#if settling}
  <SettlementDialog existing={settling.existing} transfer={settling.transfer} {defaultCurrency} onclose={() => (settling = undefined)} />
{/if}

<style>
  .columns {
    display: grid;
    grid-template-columns: minmax(0, 1fr) 22rem;
    gap: 1.5rem;
    align-items: start;
  }
  .balances {
    order: 2;
    display: grid;
    gap: 1rem;
    position: sticky;
    top: 1rem;
  }
  .balances section {
    padding: 1rem 1.1rem;
    display: grid;
    gap: 0.5rem;
  }
  .balances ul,
  .months ul {
    list-style: none;
    margin: 0;
    padding: 0;
  }
  .balances li {
    display: flex;
    align-items: center;
    gap: 0.5rem;
    padding: 0.3rem 0;
  }
  .balances h3 {
    margin-top: 0.5rem;
  }
  .gets {
    color: var(--primary);
    font-weight: 600;
  }
  .owes {
    color: var(--error);
    font-weight: 600;
  }
  .months {
    display: grid;
    gap: 1.5rem;
  }
  .month-head {
    display: flex;
    align-items: baseline;
    gap: 1rem;
    flex-wrap: wrap;
    margin-bottom: 0.5rem;
  }
  .months li + li {
    border-top: 1px solid var(--border);
  }
  .expense {
    display: flex;
    align-items: center;
    gap: 1rem;
    width: 100%;
    background: none;
    border: 0;
    padding: 0.6rem 1rem;
    text-align: left;
    cursor: pointer;
    border-radius: var(--radius);
  }
  .expense:hover {
    background: var(--surface-2);
  }
  .date {
    width: 3.5rem;
    flex: none;
  }
  .text {
    display: grid;
  }
  .desc {
    display: flex;
    align-items: center;
    gap: 0.4rem;
    flex-wrap: wrap;
    font-weight: 550;
  }
  .money {
    display: grid;
    justify-items: end;
    font-variant-numeric: tabular-nums;
    white-space: nowrap;
  }
  @media (max-width: 1000px) {
    .columns {
      grid-template-columns: 1fr;
    }
    .balances {
      order: 0;
      position: static;
    }
  }
</style>
