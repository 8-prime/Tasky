<script lang="ts">
  import { tick } from 'svelte';
  import { ExpenseKind } from '../../lib/api/tasky-api';
  import { app } from '../../lib/app.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import { MAX_LINE_NAME, expenseShares, formatMoney, remainder, type LineDraft, type LineInput } from '../../lib/domain/expenses';
  import { newKey } from '../../lib/domain/recipe';

  /**
   * The "Itemize" part of the expense dialog: receipt lines with name, amount and the people who
   * share each one, then what's left for the expense's own people and what everyone owes.
   * Enter moves from name to amount to the next line (adding one at the end), so a long receipt
   * can be typed without the mouse.
   */
  let {
    lines = $bindable(),
    valid,
    invalid,
    currency,
    amountMinor,
    split,
  }: {
    lines: LineDraft[];
    /** The lines that parse, in order. */
    valid: LineInput[];
    /** Keys of lines that don't parse. */
    invalid: Set<string>;
    currency: string;
    /** The expense's amount, if it's valid. */
    amountMinor: number | undefined;
    /** The expense's people, who share the rest. */
    split: string[];
  } = $props();

  let root = $state<HTMLElement>();
  const memberIds = $derived(app.members.map((m) => m.user_id));
  const sum = $derived(valid.reduce((s, l) => s + l.amountMinor, 0));
  const rest = $derived(amountMinor === undefined ? undefined : remainder(amountMinor, valid.map((l) => ({ amount_minor: l.amountMinor, split_among: l.splitAmong }))));
  const owed = $derived(
    amountMinor === undefined || split.length === 0
      ? []
      : [
          ...expenseShares(
            { amount_minor: amountMinor, split_among: split, kind: ExpenseKind.Expense },
            valid.map((l) => ({ amount_minor: l.amountMinor, split_among: l.splitAmong })),
          ),
        ].sort(([a], [b]) => order(a) - order(b)),
  );
  const restPeople = $derived(split.length === memberIds.length && memberIds.every((m) => split.includes(m)) ? 'everyone' : names(split));

  /** Members in household order, then anyone else by id. */
  function order(user: string): number {
    const i = memberIds.indexOf(user);
    return i < 0 ? memberIds.length : i;
  }

  function names(users: string[]): string {
    const n = [...users].sort((a, b) => order(a) - order(b)).map((u) => app.name(u));
    return n.length <= 1 ? (n[0] ?? 'nobody') : `${n.slice(0, -1).join(', ')} and ${n.at(-1)}`;
  }

  /** The household's members, plus anyone a line names who isn't a member any more. */
  const people = (l: LineDraft) => [...memberIds, ...l.split.filter((u) => !memberIds.includes(u))];

  async function focus(key: string, field: 'name' | 'amount') {
    await tick();
    root?.querySelector<HTMLInputElement>(`input[data-key="${key}"][data-field="${field}"]`)?.focus();
  }

  function addLine() {
    const line: LineDraft = { key: newKey(), name: '', amount: '', split: split.length ? memberIds.filter((m) => split.includes(m)) : [...memberIds] };
    lines = [...lines, line];
    focus(line.key, 'name');
  }

  function remove(i: number) {
    const next = lines[i + 1] ?? lines[i - 1];
    lines = lines.filter((_, n) => n !== i);
    if (next) focus(next.key, 'name');
  }

  function move(i: number, by: -1 | 1, field?: 'name' | 'amount') {
    const j = i + by;
    if (j < 0 || j >= lines.length) return;
    const next = [...lines];
    [next[i], next[j]] = [next[j], next[i]];
    lines = next;
    if (field) focus(next[j].key, field);
  }

  function toggle(l: LineDraft, user: string) {
    l.split = l.split.includes(user) ? l.split.filter((u) => u !== user) : people(l).filter((m) => m === user || l.split.includes(m));
  }

  /** Enter: name → amount → next line's name (a new line after the last). Alt+↑/↓ moves the line. */
  function key(e: KeyboardEvent, i: number, field: 'name' | 'amount') {
    if (e.altKey && (e.key === 'ArrowUp' || e.key === 'ArrowDown')) {
      e.preventDefault();
      move(i, e.key === 'ArrowUp' ? -1 : 1, field);
      return;
    }
    if (e.key !== 'Enter') return;
    e.preventDefault(); // not the dialog's submit
    if (field === 'name') focus(lines[i].key, 'amount');
    else if (i + 1 < lines.length) focus(lines[i + 1].key, 'name');
    else if (lines[i].name.trim() || lines[i].amount.trim()) addLine();
  }
</script>

<section class="items" bind:this={root} aria-label="Items">
  <span class="legend">Items · {valid.length} {valid.length === 1 ? 'item' : 'items'}, {formatMoney(sum, currency)}</span>
  <ol class="lines">
    {#each lines as l, i (l.key)}
      <li class="line" class:bad={invalid.has(l.key)}>
        <input
          class="name"
          data-key={l.key}
          data-field="name"
          bind:value={l.name}
          maxlength={MAX_LINE_NAME}
          placeholder="Item"
          aria-label="Item {i + 1}"
          aria-invalid={invalid.has(l.key) && !l.name.trim()}
          onkeydown={(e) => key(e, i, 'name')}
        />
        <input
          class="amount"
          data-key={l.key}
          data-field="amount"
          bind:value={l.amount}
          inputmode="decimal"
          placeholder="0.00"
          aria-label="Price of item {i + 1}"
          aria-invalid={invalid.has(l.key) && !!l.name.trim()}
          onkeydown={(e) => key(e, i, 'amount')}
        />
        <span class="who" role="group" aria-label="Shared by (item {i + 1})">
          {#each people(l) as user (user)}
            <button
              type="button"
              class="pick"
              aria-pressed={l.split.includes(user)}
              title="{app.name(user)}: click to include or leave out, double-click for only {app.name(user)}"
              onclick={(e) => (e.shiftKey ? (l.split = [user]) : toggle(l, user))}
              ondblclick={() => (l.split = [user])}>{app.name(user)}</button
            >
          {/each}
        </span>
        <span class="tools">
          <button class="icon-btn" type="button" onclick={() => move(i, -1)} disabled={i === 0} title="Move up (Alt+↑)"><Icon name="up" size={16} label="Move item {i + 1} up" /></button>
          <button class="icon-btn" type="button" onclick={() => move(i, 1)} disabled={i === lines.length - 1} title="Move down (Alt+↓)"
            ><Icon name="down" size={16} label="Move item {i + 1} down" /></button
          >
          <button class="icon-btn danger" type="button" onclick={() => remove(i)} title="Remove item"><Icon name="trash" size={16} label="Remove item {i + 1}" /></button>
        </span>
        {#if l.split.length === 0}<span class="error-text full">Choose at least one person.</span>{/if}
      </li>
    {/each}
  </ol>
  <div class="row">
    <button type="button" class="btn" onclick={addLine}><Icon name="plus" size={18} /> Add item</button>
    <span class="grow"></span>
    {#if rest !== undefined}
      <span class="rest" class:negative={rest < 0}>
        Rest, shared by {restPeople}: <strong>{formatMoney(rest, currency)}</strong>
      </span>
    {/if}
  </div>
  {#if rest !== undefined && rest < 0}
    <p class="error-text">The items add up to more than the amount, so the rest is credited to {restPeople}.</p>
  {/if}
  {#if owed.length > 0}
    <ul class="owed" aria-label="Each person's share">
      {#each owed as [user, share] (user)}
        <li><span>{app.name(user)}</span> <strong>{formatMoney(share, currency)}</strong></li>
      {/each}
    </ul>
  {/if}
  <p class="help">
    <kbd>Enter</kbd> goes to the price, then to the next item. Negative prices are for returns and discounts. Click a name to include or leave someone out,
    double-click for only them.
  </p>
</section>

<style>
  .items {
    display: grid;
    gap: 0.5rem;
  }
  .legend {
    font-size: 0.85rem;
    color: var(--muted);
    font-weight: 550;
  }
  .lines {
    list-style: none;
    margin: 0;
    padding: 0 0.1rem 0 0;
    display: grid;
    gap: 0.35rem;
    max-height: min(50vh, 30rem);
    overflow-y: auto;
  }
  .line {
    display: grid;
    grid-template-columns: minmax(7rem, 1fr) 6rem auto auto;
    gap: 0.25rem 0.4rem;
    align-items: center;
    padding: 0.1rem;
  }
  .line.bad .name {
    border-color: var(--error);
  }
  .amount {
    text-align: right;
    font-variant-numeric: tabular-nums;
  }
  .who {
    display: flex;
    flex-wrap: wrap;
    gap: 0.2rem;
    max-width: 16rem;
  }
  .pick {
    border: 1px solid var(--border);
    background: var(--surface);
    color: var(--muted);
    border-radius: 999px;
    padding: 0.1rem 0.5rem;
    font-size: 0.78rem;
    font-weight: 600;
    cursor: pointer;
    max-width: 7rem;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    touch-action: manipulation;
    user-select: none;
  }
  .pick[aria-pressed='true'] {
    background: var(--accent);
    border-color: var(--accent);
    color: var(--on-accent);
  }
  .tools {
    display: flex;
  }
  .tools .icon-btn {
    width: 1.8rem;
    height: 1.8rem;
  }
  .tools .icon-btn:disabled {
    opacity: 0.35;
    cursor: default;
  }
  .full {
    grid-column: 1 / -1;
  }
  .rest {
    font-size: 0.9rem;
    font-variant-numeric: tabular-nums;
    text-align: right;
  }
  .rest.negative {
    color: var(--error);
    background: var(--error-soft);
    border-radius: var(--radius-sm);
    padding: 0.15rem 0.5rem;
  }
  .owed {
    list-style: none;
    margin: 0;
    padding: 0.5rem 0.75rem;
    border-radius: var(--radius-sm);
    background: var(--surface-2);
    display: flex;
    flex-wrap: wrap;
    gap: 0.3rem 1.2rem;
    font-size: 0.9rem;
    font-variant-numeric: tabular-nums;
  }
  @media (max-width: 600px) {
    .line {
      grid-template-columns: 1fr 5.5rem auto;
      padding-bottom: 0.4rem;
      border-bottom: 1px solid var(--border);
    }
    .who {
      grid-column: 1 / -1;
      grid-row: 2;
      max-width: none;
    }
    .tools {
      grid-column: 3;
      grid-row: 1;
    }
  }
</style>
