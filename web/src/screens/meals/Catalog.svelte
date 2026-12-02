<script lang="ts">
  import { app } from '../../lib/app.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import MealImage from '../../lib/components/MealImage.svelte';
  import { today } from '../../lib/domain/dates';
  import {
    DIET_LABELS,
    DIFFICULTY_LABELS,
    HISTORY_LABELS,
    SORT_LABELS,
    activeFilterCount,
    filterFromQuery,
    filterMeals,
    filterToQuery,
    formatMinutes,
    totalMinutes,
    type MealFilter,
    type MealSort,
  } from '../../lib/domain/mealFilter';
  import type { MealRow } from '../../lib/domain/rows';
  import { link, router } from '../../lib/router.svelte';
  import AddToListDialog from '../plan/AddToListDialog.svelte';
  import FilterPanel from './FilterPanel.svelte';
  import NewMealButton from './NewMealButton.svelte';

  const db = $derived(app.db);
  // The filter lives in the URL query, so it survives reloads and can be bookmarked.
  const filter = $derived(filterFromQuery(router.query));
  const shown = $derived(
    filterMeals(db.meals, filter, { ingredientsByMeal: db.ingredientsByMeal, items: db.items, planEntries: db.planEntries, today: today() }),
  );
  const active = $derived(activeFilterCount(filter));

  function setFilter(next: MealFilter) {
    const q = filterToQuery(next).toString();
    router.navigate(q ? `/meals?${q}` : '/meals', { replace: true, keepScroll: true });
  }

  const without = <T,>(xs: T[], x: T) => xs.filter((v) => v !== x);
  const itemName = (id: string) => db.items.get(id)?.name ?? 'Unknown item';

  /** The active filters as removable chips. */
  const chips = $derived.by(() => {
    const f = filter;
    const out: Array<{ key: string; label: string; remove: () => MealFilter }> = [];
    for (const id of f.include) out.push({ key: `w${id}`, label: `With ${itemName(id)}`, remove: () => ({ ...f, include: without(f.include, id) }) });
    for (const id of f.exclude) out.push({ key: `x${id}`, label: `Without ${itemName(id)}`, remove: () => ({ ...f, exclude: without(f.exclude, id) }) });
    if (f.maxMinutes != null) out.push({ key: 't', label: `≤ ${f.maxMinutes} min`, remove: () => ({ ...f, maxMinutes: undefined }) });
    for (const d of f.difficulty) out.push({ key: `d${d}`, label: DIFFICULTY_LABELS[d], remove: () => ({ ...f, difficulty: without(f.difficulty, d) }) });
    for (const c of f.course) out.push({ key: `c${c}`, label: c, remove: () => ({ ...f, course: without(f.course, c) }) });
    for (const c of f.cuisine) out.push({ key: `k${c}`, label: c, remove: () => ({ ...f, cuisine: without(f.cuisine, c) }) });
    for (const d of f.diets) out.push({ key: `v${d}`, label: DIET_LABELS[d], remove: () => ({ ...f, diets: without(f.diets, d) }) });
    for (const t of f.tags) out.push({ key: `g${t}`, label: `#${t}`, remove: () => ({ ...f, tags: without(f.tags, t) }) });
    if (f.history) out.push({ key: 'h', label: HISTORY_LABELS[f.history], remove: () => ({ ...f, history: undefined }) });
    return out;
  });

  function clearAll() {
    setFilter({ ...filterFromQuery(new URLSearchParams()), query: filter.query, sort: filter.sort });
  }

  /** The meal whose ingredients are being added to a list, straight from its card (#17). */
  let adding = $state<MealRow>();

  let searchInput = $state<HTMLInputElement>();
  let drawer = $state(false);

  function onkeydown(e: KeyboardEvent) {
    const t = e.target as HTMLElement;
    if (e.key === '/' && !t.closest('input, textarea, select, [contenteditable]')) {
      e.preventDefault();
      searchInput?.focus();
    }
    if (e.key === 'Escape' && drawer && !adding) drawer = false;
  }
</script>

<svelte:window {onkeydown} />

<div class="page wide">
  <div class="page-header">
    <h1>Meals</h1>
    <NewMealButton />
  </div>

  <div class="layout">
    <div class="backdrop" class:open={drawer} onclick={() => (drawer = false)} role="presentation"></div>
    <aside class="filters" class:open={drawer} aria-label="Filters">
      <div class="drawer-head">
        <h2 class="grow">Filters</h2>
        <button class="icon-btn" type="button" onclick={() => (drawer = false)}><Icon name="close" label="Close filters" /></button>
      </div>
      <FilterPanel {filter} onchange={setFilter} />
    </aside>

    <section class="results" aria-label="Meals">
      <div class="toolbar">
        <label class="search row grow">
          <Icon name="search" size={18} />
          <input
            bind:this={searchInput}
            value={filter.query}
            oninput={(e) => setFilter({ ...filter, query: e.currentTarget.value })}
            type="search"
            placeholder="Search meals and ingredients (press /)"
            aria-label="Search meals and ingredients"
          />
        </label>
        <button class="btn outlined drawer-btn" type="button" onclick={() => (drawer = true)}>
          <Icon name="filter" size={18} /> Filters{active ? ` (${active})` : ''}
        </button>
        <label class="sort row">
          <span class="muted small">Sort</span>
          <select value={filter.sort} onchange={(e) => setFilter({ ...filter, sort: e.currentTarget.value as MealSort })} aria-label="Sort meals">
            {#each Object.entries(SORT_LABELS) as [value, label] (value)}<option {value}>{label}</option>{/each}
          </select>
        </label>
      </div>

      {#if chips.length}
        <div class="chips" aria-label="Active filters">
          {#each chips as c (c.key)}
            <button type="button" class="chip filter-chip" onclick={() => setFilter(c.remove())} title="Remove this filter">
              {c.label} <Icon name="close" size={12} />
            </button>
          {/each}
          <button type="button" class="btn small clear" onclick={clearAll}>Clear all</button>
        </div>
      {/if}

      {#if db.meals.length === 0}
        <p class="empty">No meals yet. Add the dishes you cook often, with their ingredients and recipe, to plan them and fill the list in one go.</p>
      {:else if shown.length === 0}
        <p class="empty">No meal matches{filter.query.trim() ? ` “${filter.query.trim()}”` : ''}{active ? ' these filters' : ''}.</p>
      {:else}
        <p class="count muted small">{shown.length} of {db.meals.length} {db.meals.length === 1 ? 'meal' : 'meals'}</p>
        <ul class="grid">
          {#each shown as m (m.id)}
            {@const total = totalMinutes(m)}
            <li class="cell">
              <a class="card meal" href="/meals/{m.id}" onclick={link}>
                <div class="photo"><MealImage url={m.image_url} name={m.name} /></div>
                <div class="body">
                  <span class="name">{m.name}</span>
                  <span class="meta">
                    {#if total != null}<span class="time"><Icon name="clock" size={14} /> {formatMinutes(total)}</span>{/if}
                    {#if m.difficulty}<span class="chip">{DIFFICULTY_LABELS[m.difficulty]}</span>{/if}
                    {#each m.diets ?? [] as d (d)}<span class="chip diet">{DIET_LABELS[d]}</span>{/each}
                  </span>
                </div>
              </a>
              {#if db.ingredientsByMeal.get(m.id)?.length}
                <button
                  class="icon-btn add-to-list"
                  type="button"
                  onclick={() => (adding = m)}
                  title="Add ingredients to a grocery list ({m.default_servings} {m.default_servings === 1 ? 'serving' : 'servings'})"
                >
                  <Icon name="cart" size={18} label="Add {m.name} to list" />
                </button>
              {/if}
            </li>
          {/each}
        </ul>
      {/if}
    </section>
  </div>
</div>

{#if adding}
  <AddToListDialog meal={{ row: adding, servings: adding.default_servings }} onclose={() => (adding = undefined)} />
{/if}

<style>
  .wide {
    max-width: 1500px;
  }
  .layout {
    display: grid;
    grid-template-columns: 15.5rem minmax(0, 1fr);
    gap: 1.75rem;
    align-items: start;
  }
  .filters {
    position: sticky;
    top: 1rem;
    max-height: calc(100vh - 2rem);
    overflow: auto;
    padding-right: 0.25rem;
  }
  .drawer-head,
  .drawer-btn,
  .backdrop {
    display: none;
  }
  .toolbar {
    display: flex;
    gap: 0.75rem;
    align-items: center;
    flex-wrap: wrap;
  }
  .search {
    color: var(--muted);
    min-width: 14rem;
  }
  .sort select {
    width: auto;
  }
  .chips {
    display: flex;
    flex-wrap: wrap;
    gap: 0.35rem;
    align-items: center;
    margin-top: 0.75rem;
  }
  .filter-chip {
    border: 0;
    cursor: pointer;
    background: var(--primary-soft);
    color: var(--text);
    font-size: 0.8rem;
    padding: 0.2rem 0.55rem;
  }
  .filter-chip:hover {
    background: var(--surface-3);
  }
  .clear {
    min-height: 0;
    padding: 0.15rem 0.6rem;
    font-size: 0.85rem;
  }
  .count {
    margin: 0.75rem 0 0.5rem;
  }
  .grid {
    list-style: none;
    margin: 0;
    padding: 0;
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(13.5rem, 1fr));
    gap: 1rem;
  }
  .cell {
    position: relative;
  }
  .add-to-list {
    position: absolute;
    top: 0.5rem;
    right: 0.5rem;
    background: var(--surface);
    box-shadow: var(--shadow);
  }
  .add-to-list:hover {
    background: var(--primary-soft);
  }
  .meal {
    display: flex;
    flex-direction: column;
    height: 100%;
    overflow: hidden;
    color: var(--text);
    text-decoration: none;
    transition: box-shadow 0.15s, border-color 0.15s;
  }
  .meal:hover {
    border-color: var(--primary);
    box-shadow: var(--shadow);
  }
  .photo {
    aspect-ratio: 4 / 3;
  }
  .body {
    display: grid;
    gap: 0.35rem;
    padding: 0.6rem 0.75rem 0.75rem;
  }
  .name {
    font-weight: 600;
    overflow-wrap: anywhere;
  }
  .meta {
    display: flex;
    flex-wrap: wrap;
    gap: 0.3rem;
    align-items: center;
    font-size: 0.8rem;
    color: var(--muted);
  }
  .time {
    display: inline-flex;
    align-items: center;
    gap: 0.2rem;
    margin-right: 0.15rem;
  }
  .diet {
    background: color-mix(in srgb, var(--accent) 45%, var(--surface));
    color: var(--text);
  }
  @media (max-width: 900px) {
    .layout {
      grid-template-columns: minmax(0, 1fr);
    }
    .drawer-btn {
      display: inline-flex;
    }
    .filters {
      position: fixed;
      z-index: 30;
      top: 0;
      left: 0;
      bottom: 0;
      max-height: none;
      width: min(20rem, 90vw);
      padding: 1rem;
      background: var(--bg);
      box-shadow: var(--shadow);
      transform: translateX(-105%);
      transition: transform 0.2s;
    }
    .filters.open {
      transform: none;
    }
    .drawer-head {
      display: flex;
      align-items: center;
      margin-bottom: 0.5rem;
    }
    .backdrop.open {
      display: block;
      position: fixed;
      inset: 0;
      z-index: 29;
      background: rgb(10 20 18 / 0.45);
    }
  }
</style>
