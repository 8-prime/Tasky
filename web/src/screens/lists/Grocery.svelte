<script lang="ts">
  import { app } from '../../lib/app.svelte';
  import CategorySelect from '../../lib/components/CategorySelect.svelte';
  import Dialog from '../../lib/components/Dialog.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import ItemInput from '../../lib/components/ItemInput.svelte';
  import UnitInput from '../../lib/components/UnitInput.svelte';
  import { copyText } from '../../lib/clipboard';
  import type { CategoryRow, ContributionRow, ItemRow, ListRow } from '../../lib/domain/rows';
  import { groceryText } from '../../lib/domain/shareText';
  import { groups as groupLines, lines as buildLines, type ListLine } from '../../lib/domain/shoppingList';
  import { format, formatAmount, number, parseAmount } from '../../lib/domain/units';
  import { link } from '../../lib/router.svelte';
  import { normalizeName } from '../../lib/sync/opApplier';
  import { clearedText } from '../../lib/toasts.svelte';
  import ListHeader from './ListHeader.svelte';

  let { list, onrename, ondelete }: { list: ListRow; onrename: () => void; ondelete: () => void } = $props();

  const db = $derived(app.db);

  function clearChecked() {
    const undo = app.repo.clearChecked(list.id);
    app.offerUndo(clearedText(undo?.count ?? 0), undo);
  }
  const store = $derived(db.stores.find((s) => s.id === app.selectedStoreId));
  const lines = $derived(
    buildLines(
      db.contributions.filter((c) => c.list_id === list.id),
      db.items,
      db.categories,
      store,
    ),
  );
  const groups = $derived(groupLines(lines));
  const checked = $derived(lines.filter((l) => l.checked));

  // ----- add form -----
  let name = $state('');
  let amount = $state('');
  let unit = $state('');
  let note = $state('');
  let categoryId = $state<string | undefined>(undefined);
  let added = $state<string | undefined>(undefined);
  let nameInput = $state<HTMLInputElement>();
  const existing = $derived(db.itemsByName.get(normalizeName(name)));
  const amountError = $derived(amount.trim() !== '' && parseAmount(amount) === undefined);

  function categoryLine(c: CategoryRow | undefined, automatic: boolean) {
    const n = c?.name ?? 'Other';
    return automatic ? `Category: ${n} (automatic)` : `Category: ${n}`;
  }

  function add(e: SubmitEvent) {
    e.preventDefault();
    if (!name.trim() || amountError) return;
    app.repo.addToList(list.id, name, parseAmount(amount), unit || undefined, note || undefined, existing ? undefined : categoryId);
    added = name.trim();
    name = amount = unit = note = '';
    categoryId = undefined;
    nameInput?.focus();
  }

  function pick(item: ItemRow) {
    if (!unit.trim()) unit = item.default_unit ?? '';
  }

  function toggle(line: ListLine) {
    if (line.checked) app.repo.uncheckLine(list.id, line.itemId);
    else app.repo.checkLine(list.id, line.itemId);
  }

  // ----- line details and item editing -----
  let openLine = $state<string | undefined>(undefined);
  const lineDetails = $derived(lines.find((l) => l.itemId === openLine));
  let editingItem = $state<ItemRow | undefined>(undefined);
  let editName = $state('');
  let editUnit = $state('');
  let editCategory = $state<string | undefined>(undefined);

  function startEditItem(itemId: string) {
    const item = db.items.get(itemId);
    if (!item) return;
    openLine = undefined;
    editingItem = item;
    editName = item.name;
    editUnit = item.default_unit ?? '';
    editCategory = db.categories.get(item.category_id)?.id;
  }

  // ----- editing one contribution (amount, unit, note) -----
  let editingContribution = $state<{ itemName: string; row: ContributionRow } | undefined>(undefined);
  let cAmount = $state('');
  let cUnit = $state('');
  let cNote = $state('');
  const cAmountError = $derived(cAmount.trim() !== '' && parseAmount(cAmount) === undefined);

  function startEditContribution(itemName: string, row: ContributionRow) {
    openLine = undefined;
    editingContribution = { itemName, row };
    cAmount = row.amount != null ? number(row.amount) : '';
    cUnit = row.unit ?? '';
    cNote = row.note ?? '';
  }

  function supportText(line: ListLine) {
    if (line.checked) return line.checkedBy.length ? `✓ ${line.checkedBy.map((u) => app.name(u)).join(', ')}` : '';
    return line.notes.join(' · ');
  }
</script>

<div class="page">
  <ListHeader
    title={list.name}
    oncopy={() => copyText(groceryText(list.name, groups, checked, 'Other'))}
    {onrename}
    {ondelete}
  >
    <label class="store row">
      <Icon name="store" size={18} />
      <span class="visually-hidden">Store</span>
      <select value={app.selectedStoreId ?? ''} onchange={(e) => app.selectStore(e.currentTarget.value || undefined)}>
        <option value="">Default order</option>
        {#each db.stores as s (s.id)}<option value={s.id}>{s.name}</option>{/each}
      </select>
    </label>
    <a class="btn small" href="/settings#stores" onclick={link}>Stores &amp; categories…</a>
  </ListHeader>

  <div class="columns">
    <form class="card add" onsubmit={add} aria-label="Add item">
      <h2>Add item</h2>
      <ItemInput bind:value={name} bind:inputEl={nameInput} onpick={pick} autofocus />
      <div class="pair">
        <label class="field">
          Amount
          <input bind:value={amount} inputmode="decimal" aria-invalid={amountError} placeholder="e.g. 500" />
        </label>
        <UnitInput bind:value={unit} />
      </div>
      {#if existing}
        {@const c = db.categories.of(existing)}
        <p class="help">{categoryLine(c.category, c.automatic)}</p>
      {:else if name.trim()}
        <CategorySelect bind:value={categoryId} itemName={name} />
      {/if}
      <label class="field">Note<input bind:value={note} maxlength="1000" /></label>
      <button class="btn filled" type="submit" disabled={!name.trim() || amountError}><Icon name="plus" size={18} /> Add</button>
      {#if added}<p class="help" role="status">Added {added}</p>{/if}
    </form>

    <div class="items">
      {#if lines.length === 0}
        <p class="empty">Nothing to buy. Add items here, or add meals from the planner.</p>
      {/if}
      {#each groups as group (group.category?.id ?? '')}
        <section>
          <h3>{group.category?.name ?? 'Other'}</h3>
          <ul class="card">
            {#each group.lines as line (line.itemId)}
              {@render row(line)}
            {/each}
          </ul>
        </section>
      {/each}
      {#if checked.length > 0}
        <section>
          <div class="row">
            <h3 class="grow">Checked ({checked.length})</h3>
            <button class="btn" type="button" onclick={clearChecked}>Clear checked</button>
          </div>
          <ul class="card">
            {#each checked as line (line.itemId)}
              {@render row(line)}
            {/each}
          </ul>
        </section>
      {/if}
    </div>
  </div>
</div>

{#snippet row(line: ListLine)}
  {@const support = supportText(line)}
  {@const amounts = format(line.open)}
  <li class:checked={line.checked}>
    <input type="checkbox" checked={line.checked} onchange={() => toggle(line)} aria-label={line.name} />
    <button class="line grow" type="button" onclick={() => toggle(line)}>
      <span class="name">{line.name}</span>
      {#if support}<span class="muted small">{support}</span>{/if}
    </button>
    {#if amounts}<span class="amount">{amounts}</span>{/if}
    <button class="icon-btn" type="button" onclick={() => (openLine = line.itemId)} title="Details"><Icon name="more" size={18} label="Details for {line.name}" /></button>
  </li>
{/snippet}

{#if lineDetails}
  {@const l = lineDetails}
  <Dialog title={l.name} onclose={() => (openLine = undefined)}>
    <CategorySelect
      value={l.automaticCategory ? undefined : l.category?.id}
      itemName={l.name}
      onchange={(id) => app.repo.setItemCategory(l.itemId, id)}
    />
    <!-- One row per contribution (manual ones and those from planned meals); click to edit it. -->
    {#each l.contributions as c (c.id)}
      {@const text = [formatAmount(c.amount, c.unit), c.note].filter(Boolean).join(' · ')}
      <button type="button" class="contribution" class:done={c.purchased} onclick={() => startEditContribution(l.name, c)}>
        <span class="grow">{text || 'No amount'}</span>
        <Icon name="edit" size={16} label="Edit amount" />
      </button>
    {/each}
    {#snippet actions()}
      <button type="button" class="btn danger" onclick={() => { app.offerUndo(`Deleted “${l.name}”`, app.repo.removeLine(list.id, l.itemId)); openLine = undefined; }}>Remove from list</button>
      <span class="grow"></span>
      <button type="button" class="btn" onclick={() => startEditItem(l.itemId)}>Edit item</button>
      <button type="button" class="btn filled" onclick={() => (openLine = undefined)}>Close</button>
    {/snippet}
  </Dialog>
{/if}

{#if editingContribution}
  {@const ec = editingContribution}
  <Dialog
    title={ec.itemName}
    onclose={() => (editingContribution = undefined)}
    onsubmit={() => {
      if (cAmountError) return;
      app.repo.updateContribution(ec.row, parseAmount(cAmount), cUnit, cNote);
      editingContribution = undefined;
    }}
  >
    <div class="pair">
      <label class="field">
        Amount
        <input bind:value={cAmount} inputmode="decimal" aria-invalid={cAmountError} placeholder="e.g. 500" />
      </label>
      <UnitInput bind:value={cUnit} />
    </div>
    <label class="field">Note<input bind:value={cNote} maxlength="1000" /></label>
    {#snippet actions()}
      <button type="button" class="btn" onclick={() => (editingContribution = undefined)}>Cancel</button>
      <button type="submit" class="btn filled" disabled={cAmountError}>Save</button>
    {/snippet}
  </Dialog>
{/if}

{#if editingItem}
  {@const item = editingItem}
  <Dialog
    title="Edit item"
    onclose={() => (editingItem = undefined)}
    onsubmit={() => {
      if (!editName.trim()) return;
      app.repo.updateItem(item.id, editName, editCategory, editUnit || undefined);
      editingItem = undefined;
    }}
  >
    <label class="field">Name<input bind:value={editName} maxlength="200" aria-invalid={!editName.trim()} /></label>
    <CategorySelect bind:value={editCategory} itemName={editName} />
    <UnitInput bind:value={editUnit} />
    <p class="help">The unit is suggested when this item is added. Changes apply everywhere the item is used.</p>
    {#snippet actions()}
      <button type="button" class="btn" onclick={() => (editingItem = undefined)}>Cancel</button>
      <button type="submit" class="btn filled" disabled={!editName.trim()}>Save</button>
    {/snippet}
  </Dialog>
{/if}

<style>
  .store select {
    width: auto;
    padding-block: 0.3rem;
  }
  .store {
    color: var(--muted);
  }
  .columns {
    display: grid;
    grid-template-columns: minmax(16rem, 20rem) minmax(0, 1fr);
    gap: 1.5rem;
    align-items: start;
  }
  .add {
    position: sticky;
    top: 1rem;
    padding: 1rem 1.1rem 1.1rem;
    display: grid;
    gap: 0.75rem;
  }
  .pair {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 0.5rem;
  }
  .items {
    display: grid;
    gap: 1.25rem;
  }
  section h3 {
    margin: 0 0 0.4rem 0.25rem;
  }
  ul {
    list-style: none;
    margin: 0;
    padding: 0.15rem 0;
  }
  li {
    display: flex;
    align-items: center;
    gap: 0.6rem;
    padding: 0 0.4rem 0 1rem;
  }
  li + li {
    border-top: 1px solid var(--border);
  }
  .line {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    text-align: left;
    background: none;
    border: 0;
    padding: 0.6rem 0;
    cursor: pointer;
    min-width: 0;
  }
  .name {
    overflow-wrap: anywhere;
  }
  li.checked .name {
    text-decoration: line-through;
    color: var(--muted);
  }
  .amount {
    font-variant-numeric: tabular-nums;
    color: var(--muted);
    white-space: nowrap;
  }
  .contribution {
    display: flex;
    align-items: center;
    gap: 0.5rem;
    width: 100%;
    margin: 0;
    padding: 0.4rem 0.25rem;
    background: none;
    border: 0;
    border-radius: var(--radius-sm);
    color: inherit;
    font: inherit;
    text-align: left;
    cursor: pointer;
  }
  .contribution:hover {
    background: var(--surface-2);
  }
  .contribution :global(svg) {
    color: var(--muted);
  }
  .contribution.done {
    text-decoration: line-through;
    color: var(--muted);
  }
  @media (max-width: 900px) {
    .columns {
      grid-template-columns: 1fr;
    }
    .add {
      position: static;
    }
  }
</style>
