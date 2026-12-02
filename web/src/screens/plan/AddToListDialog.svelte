<script lang="ts">
  import { ListKind } from '../../lib/api/tasky-api';
  import { app } from '../../lib/app.svelte';
  import Dialog from '../../lib/components/Dialog.svelte';
  import { listKind } from '../../lib/data';
  import { formatDay } from '../../lib/domain/dates';
  import { propose, proposeForMeal } from '../../lib/domain/mealPlanning';
  import type { MealRow, PlanEntryRow } from '../../lib/domain/rows';
  import { v7 } from '../../lib/sync/uuids';
  import { formatAmount } from '../../lib/domain/units';
  import { router } from '../../lib/router.svelte';

  /**
   * The review step: untick what you already have, then add the rest to a grocery list. Either
   * for plan [entries], or for one [meal] at some servings without a plan entry (meal page).
   */
  let {
    entries = [],
    meal,
    onclose,
  }: { entries?: PlanEntryRow[]; meal?: { row: MealRow; servings: number }; onclose: () => void } = $props();

  // Computed once when opened, like the app, so ticks don't jump around while syncing.
  const db = app.db;
  const proposals = meal
    ? proposeForMeal(meal.row, db.ingredientsByMeal.get(meal.row.id) ?? [], db.items, meal.servings, v7)
    : propose(entries, db.mealsById, db.ingredientsByMeal, db.items, app.members.length);
  const existing = app.repo.existingContributions(proposals.map((p) => p.id));
  const lists = db.lists.filter((l) => listKind(l) === ListKind.Grocery);
  let listId = $state(lists[0]?.id ?? '');
  let chosen = $state(new Set(proposals.filter((p) => !existing.has(p.id)).map((p) => p.id)));

  const groups = (() => {
    const out: Array<{ key: string; label: string; items: typeof proposals }> = [];
    for (const p of proposals) {
      const key = `${p.planEntryId}`;
      let g = out.find((x) => x.key === key);
      const when = meal ? `${meal.servings} ${meal.servings === 1 ? 'serving' : 'servings'}` : formatDay(p.date);
      if (!g) out.push((g = { key, label: `${p.mealName} · ${when}`, items: [] }));
      g.items.push(p);
    }
    return out;
  })();

  function toggle(id: string) {
    const next = new Set(chosen);
    if (next.has(id)) next.delete(id);
    else next.add(id);
    chosen = next;
  }

  function add() {
    if (!listId || chosen.size === 0) return;
    app.repo.addProposalsToList(listId, proposals.filter((p) => chosen.has(p.id)));
    const name = lists.find((l) => l.id === listId)?.name ?? '';
    app.toast(`Added ${chosen.size} ${chosen.size === 1 ? 'item' : 'items'} to ${name}`);
    onclose();
  }
</script>

<Dialog title={meal || entries.length === 1 ? 'Add to list' : 'Add week to list'} {onclose} onsubmit={add} wide>
  {#if proposals.length === 0}
    <p>{meal || entries.length === 1 ? 'This meal has no ingredients in the catalog.' : 'None of these meals have ingredients. Add them in the Meals tab.'}</p>
  {:else if lists.length === 0}
    <p>There’s no grocery list yet. Create one on the Lists page first.</p>
  {:else}
    <label class="field">
      List
      <select bind:value={listId}>
        {#each lists as l (l.id)}<option value={l.id}>{l.name}</option>{/each}
      </select>
    </label>
    <p class="help">Untick what you already have at home.</p>
    {#each groups as g (g.key)}
      <fieldset>
        <legend>{g.label}</legend>
        {#each g.items as p (p.id)}
          {@const done = existing.has(p.id)}
          <label class="proposal" class:done>
            <input type="checkbox" checked={chosen.has(p.id)} disabled={done} onchange={() => toggle(p.id)} />
            <span class="grow">{p.itemName}{#if p.note}<span class="muted small">{` · ${p.note}`}</span>{/if}</span>
            {#if done}<span class="chip">already added</span>{/if}
            <span class="muted">{formatAmount(p.amount, p.unit)}</span>
          </label>
        {/each}
      </fieldset>
    {/each}
  {/if}
  {#snippet actions()}
    <button type="button" class="btn" onclick={onclose}>Cancel</button>
    {#if proposals.length === 0}
      <button type="button" class="btn filled" onclick={() => { onclose(); router.navigate('/meals'); }}>Go to meals</button>
    {:else}
      <button type="submit" class="btn filled" disabled={chosen.size === 0 || !listId}>Add {chosen.size} {chosen.size === 1 ? 'item' : 'items'}</button>
    {/if}
  {/snippet}
</Dialog>

<style>
  fieldset {
    border: 1px solid var(--border);
    border-radius: var(--radius-sm);
    margin: 0;
    padding: 0.4rem 0.75rem 0.5rem;
  }
  legend {
    font-weight: 600;
    font-size: 0.85rem;
    color: var(--primary);
    padding: 0 0.25rem;
  }
  .proposal {
    display: flex;
    align-items: center;
    gap: 0.6rem;
    padding: 0.3rem 0;
    cursor: pointer;
  }
  .proposal.done {
    cursor: default;
    color: var(--muted);
  }
</style>
