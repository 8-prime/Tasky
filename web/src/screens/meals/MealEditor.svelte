<script lang="ts">
  import { untrack } from 'svelte';
  import { app } from '../../lib/app.svelte';
  import Dialog from '../../lib/components/Dialog.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import ItemInput from '../../lib/components/ItemInput.svelte';
  import UnitInput from '../../lib/components/UnitInput.svelte';
  import { dialogs } from '../../lib/dialogs.svelte';
  import type { ItemRow, MealIngredientRow, MealRow } from '../../lib/domain/rows';
  import { formatAmount, number, parseAmount } from '../../lib/domain/units';
  import { router } from '../../lib/router.svelte';

  let { meal }: { meal: MealRow } = $props();

  // Details are edited as a form and saved together; only changed fields are sent.
  let name = $state(meal.name);
  let servings = $state(meal.default_servings);
  let url = $state(meal.url ?? '');
  let notes = $state(meal.notes ?? '');
  const dirty = $derived(
    name !== meal.name || servings !== meal.default_servings || url !== (meal.url ?? '') || notes !== (meal.notes ?? ''),
  );
  const servingsOk = $derived(Number.isInteger(servings) && servings >= 1 && servings <= 1000);

  // Someone else edited the meal: take their version unless this form has unsaved edits.
  const fields = (m: MealRow) => ({ name: m.name, servings: m.default_servings, url: m.url ?? '', notes: m.notes ?? '' });
  let base = fields(meal);
  $effect(() => {
    const next = fields(meal);
    untrack(() => {
      if (name === base.name && servings === base.servings && url === base.url && notes === base.notes) {
        ({ name, servings, url, notes } = next);
      }
      base = next;
    });
  });

  function save(e?: SubmitEvent) {
    e?.preventDefault();
    if (!name.trim() || !servingsOk) return;
    app.repo.updateMeal(meal, name, servings, notes, url);
    app.toast('Meal saved');
  }

  async function remove() {
    const ok = await dialogs.confirm({
      title: `Delete “${meal.name}”?`,
      text: 'Its ingredients are deleted too. Planned entries keep the meal’s name.',
    });
    if (ok) {
      app.repo.deleteMeal(meal);
      router.navigate('/meals', { replace: true });
    }
  }

  const ingredients = $derived(app.db.ingredientsByMeal.get(meal.id) ?? []);
  const itemName = (id: string) => app.db.items.get(id)?.name ?? '?';

  // ----- add ingredient -----
  let ingName = $state('');
  let ingAmount = $state('');
  let ingUnit = $state('');
  let ingNote = $state('');
  let ingInput = $state<HTMLInputElement>();
  const ingAmountError = $derived(ingAmount.trim() !== '' && parseAmount(ingAmount) === undefined);

  function addIngredient(e: SubmitEvent) {
    e.preventDefault();
    if (!ingName.trim() || ingAmountError) return;
    app.repo.addIngredient(meal.id, ingName, parseAmount(ingAmount), ingUnit || undefined, ingNote || undefined);
    ingName = ingAmount = ingUnit = ingNote = '';
    ingInput?.focus();
  }

  function pickUnit(item: ItemRow) {
    if (!ingUnit.trim()) ingUnit = item.default_unit ?? '';
  }

  // ----- edit ingredient -----
  let editing = $state<MealIngredientRow | undefined>(undefined);
  let eName = $state('');
  let eAmount = $state('');
  let eUnit = $state('');
  let eNote = $state('');
  const eAmountError = $derived(eAmount.trim() !== '' && parseAmount(eAmount) === undefined);

  function startEdit(i: MealIngredientRow) {
    editing = i;
    eName = itemName(i.item_id);
    eAmount = i.amount == null ? '' : number(i.amount);
    eUnit = i.unit ?? '';
    eNote = i.note ?? '';
  }

  function saveEdit() {
    if (!editing || !eName.trim() || eAmountError) return;
    app.repo.updateIngredient(editing, eName, parseAmount(eAmount), eUnit || undefined, eNote || undefined);
    editing = undefined;
  }
</script>

<div class="page">
  <form class="details" onsubmit={save}>
    <div class="page-header">
      <h1>{meal.name}</h1>
      <button class="btn danger" type="button" onclick={remove}><Icon name="trash" size={18} /> Delete meal</button>
      <button class="btn filled" type="submit" disabled={!dirty || !name.trim() || !servingsOk}>Save</button>
    </div>
    <div class="grid">
      <label class="field name">Name<input bind:value={name} maxlength="200" aria-invalid={!name.trim()} /></label>
      <label class="field">
        Servings
        <input type="number" min="1" max="1000" bind:value={servings} aria-invalid={!servingsOk} />
      </label>
      <label class="field wide">
        Recipe link
        <span class="row">
          <input bind:value={url} type="url" maxlength="2000" placeholder="https://…" />
          {#if meal.url}
            <a class="icon-btn" href={meal.url} target="_blank" rel="noopener noreferrer" title="Open recipe"><Icon name="link" label="Open recipe" /></a>
          {/if}
        </span>
      </label>
      <label class="field wide">Notes<textarea bind:value={notes} rows="4" maxlength="10000"></textarea></label>
    </div>
  </form>

  <h2 class="section">Ingredients</h2>
  <p class="help">The amounts are for {meal.default_servings} {meal.default_servings === 1 ? 'serving' : 'servings'} and are scaled to the planned servings when added to the list.</p>

  {#if ingredients.length === 0}
    <p class="muted">No ingredients yet.</p>
  {:else}
    <ul class="card">
      {#each ingredients as i (i.id)}
        <li>
          <span class="grow">{itemName(i.item_id)}{#if i.note}<span class="muted small">{` · ${i.note}`}</span>{/if}</span>
          <span class="amount">{formatAmount(i.amount, i.unit)}</span>
          <button class="icon-btn" type="button" onclick={() => startEdit(i)} title="Edit ingredient"><Icon name="edit" size={18} label="Edit ingredient" /></button>
          <button class="icon-btn danger" type="button" onclick={() => app.repo.deleteIngredient(i.id)} title="Delete"><Icon name="trash" size={18} label="Delete ingredient" /></button>
        </li>
      {/each}
    </ul>
  {/if}

  <form class="add card" onsubmit={addIngredient} aria-label="Add ingredient">
    <div class="item"><ItemInput bind:value={ingName} bind:inputEl={ingInput} onpick={pickUnit} /></div>
    <label class="field">Amount<input bind:value={ingAmount} inputmode="decimal" aria-invalid={ingAmountError} /></label>
    <UnitInput bind:value={ingUnit} />
    <label class="field">Note<input bind:value={ingNote} maxlength="1000" /></label>
    <button class="btn filled" type="submit" disabled={!ingName.trim() || ingAmountError}><Icon name="plus" size={18} /> Add ingredient</button>
  </form>
</div>

{#if editing}
  <Dialog title="Edit ingredient" onclose={() => (editing = undefined)} onsubmit={saveEdit}>
    <ItemInput bind:value={eName} />
    <div class="pair">
      <label class="field">Amount<input bind:value={eAmount} inputmode="decimal" aria-invalid={eAmountError} /></label>
      <UnitInput bind:value={eUnit} />
    </div>
    <label class="field">Note<input bind:value={eNote} maxlength="1000" /></label>
    {#snippet actions()}
      <button type="button" class="btn" onclick={() => (editing = undefined)}>Cancel</button>
      <button type="submit" class="btn filled" disabled={!eName.trim() || eAmountError}>Save</button>
    {/snippet}
  </Dialog>
{/if}

<style>
  .grid {
    display: grid;
    grid-template-columns: 1fr 8rem;
    gap: 0.75rem 1rem;
  }
  .wide {
    grid-column: 1 / -1;
  }
  .section {
    margin: 2rem 0 0.25rem;
  }
  ul {
    list-style: none;
    margin: 0.75rem 0;
    padding: 0.15rem 0;
  }
  li {
    display: flex;
    align-items: center;
    gap: 0.5rem;
    padding: 0.35rem 0.4rem 0.35rem 1rem;
  }
  li + li {
    border-top: 1px solid var(--border);
  }
  .amount {
    color: var(--muted);
    font-variant-numeric: tabular-nums;
  }
  .add {
    display: grid;
    grid-template-columns: 2fr 1fr 1fr 2fr auto;
    gap: 0.75rem;
    align-items: end;
    padding: 1rem;
    margin-top: 0.75rem;
  }
  .pair {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 0.5rem;
  }
  @media (max-width: 1100px) {
    .add {
      grid-template-columns: 1fr 1fr;
    }
    .add .item {
      grid-column: 1 / -1;
    }
  }
</style>
