<script lang="ts">
  import { MealSlot } from '../../lib/api/tasky-api';
  import { app } from '../../lib/app.svelte';
  import Dialog from '../../lib/components/Dialog.svelte';
  import { dialogs } from '../../lib/dialogs.svelte';
  import { formatDay, weekDays } from '../../lib/domain/dates';
  import type { PlanEntryRow } from '../../lib/domain/rows';

  let {
    entry,
    date,
    slot,
    week,
    onclose,
    onaddtolist,
  }: {
    entry?: PlanEntryRow;
    date: string;
    slot: MealSlot;
    week: string;
    onclose: () => void;
    onaddtolist: (e: PlanEntryRow) => void;
  } = $props();

  const OTHER = '__other__';
  const meals = $derived(app.db.meals);
  let mealChoice = $state(entry ? (entry.meal_id && app.db.mealsById.has(entry.meal_id) ? entry.meal_id : OTHER) : (app.db.meals[0]?.id ?? OTHER));
  let freeText = $state(entry?.free_text ?? '');
  let owner = $state(entry?.owner_user_id ?? '');
  let day = $state(entry?.date ?? date);
  let mealSlot = $state<MealSlot>(entry?.slot ?? slot);
  let servingsText = $state(entry?.servings != null ? String(entry.servings) : '');
  let note = $state(entry?.note ?? '');

  const days = $derived(weekDays(week).includes(day) ? weekDays(week) : [day, ...weekDays(week)]);
  const defaultServings = $derived(owner ? 1 : Math.max(app.members.length, 1));
  const servings = $derived(servingsText.trim() === '' ? undefined : Number(servingsText));
  const servingsOk = $derived(servings === undefined || (Number.isInteger(servings) && servings >= 1 && servings <= 1000));
  const valid = $derived(servingsOk && (mealChoice !== OTHER || freeText.trim() !== ''));
  const hasIngredients = $derived(!!entry?.meal_id && (app.db.ingredientsByMeal.get(entry.meal_id)?.length ?? 0) > 0);

  function save() {
    if (!valid) return;
    const input = {
      date: day,
      slot: mealSlot,
      ownerUserId: owner || undefined,
      mealId: mealChoice === OTHER ? undefined : mealChoice,
      freeText: mealChoice === OTHER ? freeText : undefined,
      servings,
      note,
    };
    if (entry) app.repo.updatePlanEntry(entry, input);
    else app.repo.createPlanEntry(input);
    onclose();
  }

  async function remove() {
    if (!entry) return;
    const name = (entry.meal_id && app.db.mealsById.get(entry.meal_id)?.name) || entry.free_text || '';
    const ok = await dialogs.confirm({
      title: `Delete “${name}”?`,
      text: 'Ingredients from it that haven’t been bought yet are removed from the list.',
    });
    if (ok) {
      app.repo.deletePlanEntry(entry.id);
      onclose();
    }
  }
</script>

<Dialog title={entry ? 'Edit planned meal' : 'Plan a meal'} {onclose} onsubmit={save}>
  <label class="field">
    Meal
    <!-- svelte-ignore a11y_autofocus -->
    <select bind:value={mealChoice} autofocus>
      {#each meals as m (m.id)}<option value={m.id}>{m.name}</option>{/each}
      <option value={OTHER}>Other (type a name)</option>
    </select>
  </label>
  {#if mealChoice === OTHER}
    <label class="field">What’s cooking<input bind:value={freeText} maxlength="200" aria-invalid={!freeText.trim()} /></label>
  {/if}
  <div class="pair">
    <label class="field">
      Day
      <select bind:value={day}>
        {#each days as d (d)}<option value={d}>{formatDay(d)}</option>{/each}
      </select>
    </label>
    <label class="field">
      Meal of the day
      <select bind:value={mealSlot}>
        <option value={MealSlot.Breakfast}>Breakfast</option>
        <option value={MealSlot.Lunch}>Lunch</option>
        <option value={MealSlot.Dinner}>Dinner</option>
      </select>
    </label>
  </div>
  <div class="pair">
    <label class="field">
      For
      <select bind:value={owner}>
        <option value="">Household</option>
        {#each app.members as m (m.user_id)}<option value={m.user_id}>{m.display_name}</option>{/each}
      </select>
    </label>
    <label class="field">
      Servings
      <input bind:value={servingsText} inputmode="numeric" placeholder={String(defaultServings)} aria-invalid={!servingsOk} />
    </label>
  </div>
  <p class="help">Leave servings empty for the default ({defaultServings}).</p>
  <label class="field">Note<input bind:value={note} maxlength="1000" /></label>
  {#snippet actions()}
    {#if entry}
      <button type="button" class="btn danger" onclick={remove}>Delete</button>
      {#if hasIngredients}
        <button type="button" class="btn" onclick={() => onaddtolist(entry)}>Add to list</button>
      {/if}
      <span style="flex: 1"></span>
    {/if}
    <button type="button" class="btn" onclick={onclose}>Cancel</button>
    <button type="submit" class="btn filled" disabled={!valid}>Save</button>
  {/snippet}
</Dialog>

<style>
  .pair {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 0.75rem;
  }
</style>
