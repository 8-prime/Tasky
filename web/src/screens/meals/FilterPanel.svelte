<script lang="ts">
  import { app } from '../../lib/app.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import {
    DIETS,
    DIET_LABELS,
    DIFFICULTIES,
    DIFFICULTY_LABELS,
    HISTORY_LABELS,
    TIME_LIMITS,
    filterOptions,
    type MealFilter,
    type MealHistory,
  } from '../../lib/domain/mealFilter';
  import type { ItemRow } from '../../lib/domain/rows';
  import { normalizeName } from '../../lib/sync/opApplier';

  /** The catalog's filter sidebar. Changes go straight to [onchange] (the URL). */
  let { filter, onchange }: { filter: MealFilter; onchange: (f: MealFilter) => void } = $props();

  const id = $props.id();
  const db = $derived(app.db);
  const options = $derived(filterOptions(db.meals));

  /** Items used in at least one meal, by name: the ones worth filtering by. */
  const usedItems = $derived.by(() => {
    const ids = new Set<string>();
    for (const list of db.ingredientsByMeal.values()) for (const i of list) ids.add(i.item_id);
    return db.itemList.filter((i) => ids.has(i.id));
  });

  /** Values offered for a group: the catalog's, plus selected ones that are no longer in it. */
  const withSelected = (values: string[], selected: string[]) => [
    ...values,
    ...selected.filter((s) => !values.some((v) => v.toLowerCase() === s.toLowerCase())),
  ];

  function toggle<T>(list: T[], v: T): T[] {
    return list.includes(v) ? list.filter((x) => x !== v) : [...list, v];
  }
  function toggleText(list: string[], v: string): string[] {
    return list.some((x) => x.toLowerCase() === v.toLowerCase()) ? list.filter((x) => x.toLowerCase() !== v.toLowerCase()) : [...list, v];
  }
  const hasText = (list: string[], v: string) => list.some((x) => x.toLowerCase() === v.toLowerCase());

  let containsText = $state('');
  let excludeText = $state('');

  function findItem(text: string): ItemRow | undefined {
    const key = normalizeName(text);
    return key ? usedItems.find((i) => normalizeName(i.name) === key) : undefined;
  }

  function pick(which: 'include' | 'exclude', text: string, force: boolean): boolean {
    const item = findItem(text);
    if (!item) return false;
    if (!force && item.name !== text) return false; // still typing: only exact picks from the list
    const other = which === 'include' ? 'exclude' : 'include';
    onchange({ ...filter, [which]: [...filter[which].filter((x) => x !== item.id), item.id], [other]: filter[other].filter((x) => x !== item.id) });
    return true;
  }

  function pickerKey(which: 'include' | 'exclude', e: KeyboardEvent) {
    if (e.key !== 'Enter') return;
    e.preventDefault();
    const input = e.currentTarget as HTMLInputElement;
    if (pick(which, input.value, true)) {
      if (which === 'include') containsText = '';
      else excludeText = '';
    }
  }
</script>

<div class="panel">
  <fieldset>
    <legend>Ingredients</legend>
    <label class="field">
      Contains (all of)
      <input
        bind:value={containsText}
        list="{id}-items"
        autocomplete="off"
        placeholder="Pick an ingredient"
        onkeydown={(e) => pickerKey('include', e)}
        oninput={() => {
          if (pick('include', containsText, false)) containsText = '';
        }}
      />
    </label>
    {#if filter.include.length}
      <div class="picked">
        {#each filter.include as i (i)}
          <button type="button" class="chip on" onclick={() => onchange({ ...filter, include: filter.include.filter((x) => x !== i) })}>
            {db.items.get(i)?.name ?? '?'} <Icon name="close" size={12} label="Remove" />
          </button>
        {/each}
      </div>
    {/if}
    <label class="field">
      Doesn’t contain
      <input
        bind:value={excludeText}
        list="{id}-items"
        autocomplete="off"
        placeholder="Pick an ingredient"
        onkeydown={(e) => pickerKey('exclude', e)}
        oninput={() => {
          if (pick('exclude', excludeText, false)) excludeText = '';
        }}
      />
    </label>
    {#if filter.exclude.length}
      <div class="picked">
        {#each filter.exclude as i (i)}
          <button type="button" class="chip off" onclick={() => onchange({ ...filter, exclude: filter.exclude.filter((x) => x !== i) })}>
            {db.items.get(i)?.name ?? '?'} <Icon name="close" size={12} label="Remove" />
          </button>
        {/each}
      </div>
    {/if}
    <datalist id="{id}-items">
      {#each usedItems as item (item.id)}<option value={item.name}></option>{/each}
    </datalist>
  </fieldset>

  <fieldset>
    <legend>Total time</legend>
    <label class="opt"><input type="radio" name="{id}-time" checked={filter.maxMinutes == null} onchange={() => onchange({ ...filter, maxMinutes: undefined })} /> Any</label>
    {#each TIME_LIMITS as t (t)}
      <label class="opt"><input type="radio" name="{id}-time" checked={filter.maxMinutes === t} onchange={() => onchange({ ...filter, maxMinutes: t })} /> Up to {t} min</label>
    {/each}
  </fieldset>

  <fieldset>
    <legend>Difficulty</legend>
    {#each DIFFICULTIES as d (d)}
      <label class="opt"><input type="checkbox" checked={filter.difficulty.includes(d)} onchange={() => onchange({ ...filter, difficulty: toggle(filter.difficulty, d) })} /> {DIFFICULTY_LABELS[d]}</label>
    {/each}
  </fieldset>

  <fieldset>
    <legend>Diet</legend>
    {#each DIETS as d (d)}
      <label class="opt"><input type="checkbox" checked={filter.diets.includes(d)} onchange={() => onchange({ ...filter, diets: toggle(filter.diets, d) })} /> {DIET_LABELS[d]}</label>
    {/each}
  </fieldset>

  {#each [{ key: 'course', label: 'Course' }, { key: 'cuisine', label: 'Cuisine' }, { key: 'tags', label: 'Tags' }] as const as g (g.key)}
    {@const values = withSelected(options[g.key], filter[g.key])}
    {#if values.length}
      <fieldset>
        <legend>{g.label}</legend>
        {#each values as v (v)}
          <label class="opt"><input type="checkbox" checked={hasText(filter[g.key], v)} onchange={() => onchange({ ...filter, [g.key]: toggleText(filter[g.key], v) })} /> {v}</label>
        {/each}
      </fieldset>
    {/if}
  {/each}

  <fieldset>
    <legend>History</legend>
    <label class="opt"><input type="radio" name="{id}-history" checked={!filter.history} onchange={() => onchange({ ...filter, history: undefined })} /> Any</label>
    {#each Object.entries(HISTORY_LABELS) as [value, label] (value)}
      <label class="opt">
        <input type="radio" name="{id}-history" checked={filter.history === value} onchange={() => onchange({ ...filter, history: value as MealHistory })} />
        {label}
      </label>
    {/each}
    <p class="help">Cooked means planned for today or earlier.</p>
  </fieldset>
</div>

<style>
  .panel {
    display: grid;
    gap: 1rem;
  }
  fieldset {
    border: 0;
    border-top: 1px solid var(--border);
    margin: 0;
    padding: 0.75rem 0 0;
    display: grid;
    gap: 0.3rem;
  }
  fieldset:first-child {
    border-top: 0;
    padding-top: 0;
  }
  legend {
    font-size: 0.8rem;
    font-weight: 650;
    text-transform: uppercase;
    letter-spacing: 0.06em;
    color: var(--primary);
    padding: 0;
    margin-bottom: 0.35rem;
    float: left;
    width: 100%;
  }
  .field + .field {
    margin-top: 0.4rem;
  }
  .opt {
    display: flex;
    align-items: center;
    gap: 0.5rem;
    padding: 0.1rem 0;
    cursor: pointer;
    font-size: 0.92rem;
  }
  .picked {
    display: flex;
    flex-wrap: wrap;
    gap: 0.3rem;
  }
  .picked .chip {
    border: 0;
    cursor: pointer;
    font-size: 0.8rem;
    padding: 0.15rem 0.5rem;
  }
  .chip.on {
    background: var(--accent);
    color: var(--on-accent);
  }
  .chip.off {
    background: var(--error-soft);
    color: var(--text);
    text-decoration: line-through;
  }
</style>
