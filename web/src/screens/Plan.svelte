<script lang="ts">
  import { MealSlot } from '../lib/api/tasky-api';
  import { app } from '../lib/app.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import MealImage from '../lib/components/MealImage.svelte';
  import { addDays, formatDay, isValidDate, today, weekDays, weekStart } from '../lib/domain/dates';
  import { servings } from '../lib/domain/mealPlanning';
  import type { PlanEntryRow } from '../lib/domain/rows';
  import { link, router } from '../lib/router.svelte';
  import AddToListDialog from './plan/AddToListDialog.svelte';
  import EntryDialog from './plan/EntryDialog.svelte';

  const SLOTS = [
    { slot: MealSlot.Breakfast, label: 'Breakfast' },
    { slot: MealSlot.Lunch, label: 'Lunch' },
    { slot: MealSlot.Dinner, label: 'Dinner' },
  ];

  const week = $derived.by(() => {
    const q = router.query.get('week');
    return weekStart(q && isValidDate(q) ? q : today());
  });
  const days = $derived(weekDays(week));
  const thisWeek = $derived(weekStart(today()));
  const db = $derived(app.db);
  const entries = $derived(db.planEntries.filter((e) => e.date >= week && e.date <= addDays(week, 6)));
  const onList = $derived.by(() => {
    const counts = new Map<string, number>();
    for (const c of db.contributions) if (c.plan_entry_id) counts.set(c.plan_entry_id, (counts.get(c.plan_entry_id) ?? 0) + 1);
    return counts;
  });

  function title(e: PlanEntryRow) {
    return (e.meal_id && db.mealsById.get(e.meal_id)?.name) || e.free_text || '';
  }

  function cell(day: string, slot: MealSlot) {
    return entries.filter((e) => e.date === day && e.slot === slot).sort((a, b) => title(a).toLowerCase().localeCompare(title(b).toLowerCase()));
  }

  function goto(monday: string) {
    router.navigate(monday === thisWeek ? '/plan' : `/plan?week=${monday}`);
  }

  let editing = $state<{ entry?: PlanEntryRow; date: string; slot: MealSlot } | undefined>(undefined);
  let adding = $state<PlanEntryRow[] | undefined>(undefined);

  function onkeydown(e: KeyboardEvent) {
    const t = e.target as HTMLElement;
    if (editing || adding || ['INPUT', 'TEXTAREA', 'SELECT'].includes(t.tagName) || e.altKey || e.ctrlKey || e.metaKey) return;
    if (e.key === 'ArrowLeft') goto(addDays(week, -7));
    if (e.key === 'ArrowRight') goto(addDays(week, 7));
  }
</script>

<svelte:window {onkeydown} />

<div class="page wide">
  <div class="page-header">
    <h1>Week of {formatDay(week, { day: 'numeric', month: 'long', year: 'numeric' })}</h1>
    <div class="row">
      <button class="icon-btn" type="button" onclick={() => goto(addDays(week, -7))} title="Previous week (←)"><Icon name="left" label="Previous week" /></button>
      <button class="btn outlined" type="button" onclick={() => goto(thisWeek)} disabled={week === thisWeek}>This week</button>
      <button class="icon-btn" type="button" onclick={() => goto(addDays(week, 7))} title="Next week (→)"><Icon name="right" label="Next week" /></button>
    </div>
    <button class="btn accent" type="button" onclick={() => (adding = entries)} disabled={entries.length === 0}><Icon name="cart" size={18} /> Add week to list</button>
  </div>

  <div class="grid" role="table" aria-label="Meal plan">
    <div class="corner" role="presentation"></div>
    {#each days as day (day)}
      <div class="dayhead" class:today={day === today()} role="columnheader">
        <span>{formatDay(day, { weekday: 'short' })}</span>
        <strong>{formatDay(day, { day: 'numeric', month: 'short' })}</strong>
      </div>
    {/each}
    {#each SLOTS as s (s.slot)}
      <div class="slothead" role="rowheader">{s.label}</div>
      {#each days as day (day)}
        <div class="cell" role="cell" class:today={day === today()}>
          <span class="mobile-label">{formatDay(day)} · {s.label}</span>
          {#each cell(day, s.slot) as e (e.id)}
            {@const meal = e.meal_id ? db.mealsById.get(e.meal_id) : undefined}
            {@const n = servings(e, app.members.length)}
            <div class="entry" class:with-meal={!!meal}>
              {#if meal}
                <a class="open" href="/meals/{meal.id}?entry={e.id}&servings={n}" onclick={link} title="Open the recipe for {n} {n === 1 ? 'serving' : 'servings'}">
                  <span class="thumb"><MealImage url={meal.image_url} name={meal.name} size="small" /></span>
                  <span class="title">{title(e)}</span>
                </a>
              {:else}
                <button class="open" type="button" onclick={() => (editing = { entry: e, date: e.date, slot: e.slot })}>
                  <span class="title">{title(e)}</span>
                </button>
              {/if}
              <span class="meta">
                {e.owner_user_id ? app.name(e.owner_user_id) : 'Household'} · {n}×
                {#if (onList.get(e.id) ?? 0) > 0}<span class="chip accent">on list</span>{/if}
                <button class="edit" type="button" onclick={() => (editing = { entry: e, date: e.date, slot: e.slot })} title="Edit planned meal">
                  <Icon name="edit" size={14} label="Edit planned meal" />
                </button>
              </span>
            </div>
          {/each}
          <button class="add" type="button" onclick={() => (editing = { date: day, slot: s.slot })} title="Add {s.label.toLowerCase()} on {formatDay(day)}">
            <Icon name="plus" size={16} label="Add {s.label.toLowerCase()} on {formatDay(day)}" />
          </button>
        </div>
      {/each}
    {/each}
  </div>
  <p class="help keys">Keys: <kbd>←</kbd> <kbd>→</kbd> change the week.</p>
</div>

{#if editing}
  <EntryDialog
    entry={editing.entry}
    date={editing.date}
    slot={editing.slot}
    {week}
    onclose={() => (editing = undefined)}
    onaddtolist={(e) => {
      editing = undefined;
      adding = [e];
    }}
  />
{/if}

{#if adding}
  <AddToListDialog entries={adding} onclose={() => (adding = undefined)} />
{/if}

<style>
  .wide {
    max-width: 1500px;
  }
  .grid {
    display: grid;
    grid-template-columns: 6.5rem repeat(7, minmax(0, 1fr));
    border: 1px solid var(--border);
    border-radius: var(--radius);
    overflow: hidden;
    background: var(--surface);
  }
  .dayhead,
  .slothead,
  .cell,
  .corner {
    border-right: 1px solid var(--border);
    border-bottom: 1px solid var(--border);
  }
  .dayhead {
    display: grid;
    padding: 0.5rem 0.6rem;
    background: var(--surface-2);
    font-size: 0.85rem;
  }
  .dayhead span {
    color: var(--muted);
  }
  .dayhead.today {
    background: var(--accent);
    color: var(--on-accent);
  }
  .dayhead.today span {
    color: var(--on-accent);
  }
  .corner {
    background: var(--surface-2);
  }
  .slothead {
    padding: 0.6rem;
    font-weight: 600;
    font-size: 0.85rem;
    color: var(--primary);
    background: var(--surface-2);
  }
  .cell {
    padding: 0.4rem;
    display: flex;
    flex-direction: column;
    gap: 0.3rem;
    min-height: 7rem;
  }
  .cell.today {
    background: color-mix(in srgb, var(--accent) 12%, var(--surface));
  }
  .entry {
    display: grid;
    gap: 0.1rem;
    text-align: left;
    border: 1px solid var(--border);
    background: var(--surface-2);
    border-radius: var(--radius-sm);
    padding: 0.35rem 0.5rem;
  }
  .entry:hover {
    border-color: var(--primary);
  }
  .open {
    display: flex;
    align-items: center;
    gap: 0.4rem;
    border: 0;
    background: none;
    padding: 0;
    text-align: left;
    color: var(--text);
    text-decoration: none;
    cursor: pointer;
    min-width: 0;
  }
  .open:hover .title {
    text-decoration: underline;
  }
  .with-meal .open {
    flex-direction: column;
    align-items: stretch;
    gap: 0.3rem;
  }
  .thumb {
    height: 2.75rem;
    border-radius: 4px;
    overflow: hidden;
  }
  .edit {
    margin-left: auto;
    display: inline-grid;
    place-items: center;
    border: 0;
    background: none;
    color: var(--muted);
    border-radius: 999px;
    width: 1.5rem;
    height: 1.5rem;
    cursor: pointer;
  }
  .edit:hover {
    background: var(--surface-3);
    color: var(--text);
  }
  .title {
    font-weight: 600;
    font-size: 0.9rem;
    overflow-wrap: break-word;
    hyphens: auto;
  }
  .meta {
    font-size: 0.75rem;
    color: var(--muted);
    display: flex;
    flex-wrap: wrap;
    gap: 0.25rem;
    align-items: center;
  }
  .add {
    margin-top: auto;
    align-self: flex-start;
    display: grid;
    place-items: center;
    width: 1.9rem;
    height: 1.9rem;
    border-radius: 999px;
    border: 1px dashed var(--border);
    background: transparent;
    color: var(--muted);
    cursor: pointer;
  }
  .add:hover {
    color: var(--primary);
    border-color: var(--primary);
  }
  .mobile-label {
    display: none;
  }
  .keys {
    margin-top: 0.75rem;
  }
  @media (max-width: 1000px) {
    .grid {
      display: flex;
      flex-direction: column;
    }
    .dayhead,
    .slothead,
    .corner {
      display: none;
    }
    .cell {
      min-height: 0;
      flex-direction: row;
      flex-wrap: wrap;
      align-items: center;
    }
    .mobile-label {
      display: block;
      width: 100%;
      font-size: 0.8rem;
      font-weight: 600;
      color: var(--primary);
    }
    .add {
      margin: 0;
    }
  }
</style>
