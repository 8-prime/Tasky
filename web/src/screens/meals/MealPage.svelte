<script lang="ts">
  import { MealSlot } from '../../lib/api/tasky-api';
  import { app, errorMessage } from '../../lib/app.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import MealImage from '../../lib/components/MealImage.svelte';
  import { formatDay, today, weekStart } from '../../lib/domain/dates';
  import { DIET_LABELS, DIFFICULTY_LABELS, formatMinutes, totalMinutes } from '../../lib/domain/mealFilter';
  import { servings as plannedServings } from '../../lib/domain/mealPlanning';
  import { groupBySection, scaledAmount, stepRuns } from '../../lib/domain/recipe';
  import type { MealRow } from '../../lib/domain/rows';
  import { link, router } from '../../lib/router.svelte';
  import AddToListDialog from '../plan/AddToListDialog.svelte';
  import EntryDialog from '../plan/EntryDialog.svelte';
  import ShareMealDialog from './ShareMealDialog.svelte';

  /** A meal's recipe to read: opened from the catalog, or from a plan entry (`?entry=…&servings=…`). */
  let { meal }: { meal: MealRow } = $props();

  const db = $derived(app.db);
  const entry = $derived.by(() => {
    const id = router.query.get('entry');
    const e = id ? db.planEntries.find((p) => p.id === id) : undefined;
    return e?.meal_id === meal.id ? e : undefined;
  });

  function initialServings(): number {
    const q = Number(router.query.get('servings'));
    if (Number.isInteger(q) && q >= 1 && q <= 1000) return q;
    return entry ? plannedServings(entry, app.members.length) : meal.default_servings;
  }
  let servings = $state(initialServings());
  const factor = $derived(servings / Math.max(meal.default_servings, 1));
  const step = (by: number) => (servings = Math.min(1000, Math.max(1, Math.round(servings) + by)));

  const ingredients = $derived(groupBySection(db.ingredientsByMeal.get(meal.id) ?? []));
  const runs = $derived(stepRuns(meal.steps ?? []));
  const total = $derived(totalMinutes(meal));
  const itemName = (id: string) => db.items.get(id)?.name ?? '?';
  const host = (url: string) => {
    try {
      return new URL(url).hostname.replace(/^www\./, '');
    } catch {
      return url;
    }
  };

  let planning = $state(false);
  let adding = $state(false);
  let sharing = $state(false);
  let exporting = $state(false);

  async function exportPdf() {
    exporting = true;
    try {
      const blob = await app.mealPdf(meal.id, Math.round(servings));
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `${meal.name.trim() || 'Recipe'}.pdf`;
      a.click();
      setTimeout(() => URL.revokeObjectURL(url), 60_000);
    } catch (e) {
      app.toast(`Couldn’t export the recipe: ${errorMessage(e)}`, 'error');
    } finally {
      exporting = false;
    }
  }

  function remove() {
    const back = router.path + location.search;
    app.offerUndo(`Deleted “${meal.name}”`, app.repo.deleteMeal(meal), () => router.navigate(back));
    router.navigate('/meals', { replace: true });
  }

  /** Back to wherever the meal was opened from. */
  const backHref = $derived(entry ? `/plan?week=${weekStart(entry.date)}` : '/meals');

  function onkeydown(e: KeyboardEvent) {
    const t = e.target as HTMLElement;
    if (planning || adding || sharing || e.altKey || e.ctrlKey || e.metaKey || t.closest('input, textarea, select, [contenteditable]')) return;
    if (e.key === 'e') router.navigate(`/meals/${meal.id}/edit`);
    if (e.key === '+') step(1);
    if (e.key === '-') step(-1);
  }
</script>

<svelte:window {onkeydown} />

<article class="page recipe">
  <a class="back" href={backHref} onclick={link}><Icon name="left" size={16} /> {entry ? 'Plan' : 'Meals'}</a>

  <header class="hero">
    <div class="photo"><MealImage url={meal.image_url} name={meal.name} size="hero" /></div>
    <div class="intro">
      <h1>{meal.name}</h1>
      {#if entry}
        <p class="muted small">Planned for {formatDay(entry.date)} · {entry.slot}</p>
      {/if}
      <dl class="times">
        {#if meal.prep_minutes != null}<div><dt>Prep</dt><dd>{formatMinutes(meal.prep_minutes)}</dd></div>{/if}
        {#if meal.cook_minutes != null}<div><dt>Cook</dt><dd>{formatMinutes(meal.cook_minutes)}</dd></div>{/if}
        {#if total != null}<div><dt>Total</dt><dd>{formatMinutes(total)}</dd></div>{/if}
        {#if meal.difficulty}<div><dt>Difficulty</dt><dd>{DIFFICULTY_LABELS[meal.difficulty]}</dd></div>{/if}
      </dl>
      <div class="chips">
        {#each meal.course ?? [] as c (c)}<span class="chip">{c}</span>{/each}
        {#if meal.cuisine}<span class="chip">{meal.cuisine}</span>{/if}
        {#each meal.diets ?? [] as d (d)}<span class="chip diet">{DIET_LABELS[d]}</span>{/each}
        {#each meal.tags ?? [] as t (t)}<span class="chip tag">#{t}</span>{/each}
      </div>
      <div class="actions">
        <a class="btn accent" href="/meals/{meal.id}/cook{servings !== meal.default_servings && servings >= 1 ? `?servings=${Math.round(servings)}` : ''}" onclick={link} title="Cooking mode, one step at a time"><Icon name="play" size={18} /> Cook</a>
        <button class="btn outlined" type="button" onclick={() => (planning = true)}><Icon name="calendar" size={18} /> Plan…</button>
        <button class="btn outlined" type="button" onclick={() => (adding = true)}><Icon name="cart" size={18} /> Add to list</button>
        <a class="btn outlined" href="/meals/{meal.id}/edit" onclick={link} title="Edit (E)"><Icon name="edit" size={18} /> Edit</a>
        <button class="btn outlined" type="button" onclick={() => (sharing = true)} title="Give another household a copy"><Icon name="share" size={18} /> Share</button>
        <button class="btn outlined" type="button" onclick={exportPdf} disabled={exporting} title="Download the recipe as a printable cookbook page"><Icon name="download" size={18} /> {exporting ? 'Exporting…' : 'PDF'}</button>
        <button class="btn danger" type="button" onclick={remove}><Icon name="trash" size={18} /> Delete</button>
      </div>
    </div>
  </header>

  <div class="columns">
    <section class="ingredients card" aria-labelledby="ing-title">
      <div class="ing-head">
        <h2 id="ing-title" class="grow">Ingredients</h2>
        <div class="stepper" role="group" aria-label="Servings">
          <button class="icon-btn" type="button" onclick={() => step(-1)} disabled={servings <= 1} title="Fewer servings (−)" aria-label="Fewer servings">−</button>
          <input type="number" min="1" max="1000" bind:value={servings} aria-label="Servings" />
          <button class="icon-btn" type="button" onclick={() => step(1)} disabled={servings >= 1000} title="More servings (+)"><Icon name="plus" size={16} label="More servings" /></button>
          <span class="muted small">{servings === 1 ? 'serving' : 'servings'}</span>
        </div>
      </div>
      {#if servings !== meal.default_servings && servings >= 1}
        <p class="help">Scaled from {meal.default_servings}. <button class="linkish" type="button" onclick={() => (servings = meal.default_servings)}>Reset</button></p>
      {/if}
      {#if ingredients.length === 0}
        <p class="muted">No ingredients yet.</p>
      {/if}
      {#each ingredients as g (g.title ?? '')}
        {#if g.title}<h3>{g.title}</h3>{/if}
        <ul>
          {#each g.items as i (i.id)}
            <li>
              <span class="amount">{scaledAmount(i.amount, i.unit, factor > 0 ? factor : 1)}</span>
              <span>{itemName(i.item_id)}{#if i.note}<span class="muted">{`, ${i.note}`}</span>{/if}</span>
            </li>
          {/each}
        </ul>
      {/each}
    </section>

    <div class="method">
      <section aria-labelledby="steps-title">
        <h2 id="steps-title">Steps</h2>
        {#if runs.length === 0}
          <p class="muted">No steps yet. <a href="/meals/{meal.id}/edit" onclick={link}>Add the recipe</a></p>
        {/if}
        {#each runs as r, n (n)}
          {#if r.title}<h3>{r.title}</h3>{/if}
          <ol start={r.items[0].index + 1}>
            {#each r.items as s (s.index)}<li>{s.step.text}</li>{/each}
          </ol>
        {/each}
      </section>

      {#if meal.notes}
        <section aria-labelledby="notes-title">
          <h2 id="notes-title">Notes</h2>
          <p class="notes">{meal.notes}</p>
        </section>
      {/if}

      {#if meal.url}
        <p class="source"><Icon name="link" size={16} /> Source: <a href={meal.url} target="_blank" rel="noopener noreferrer">{host(meal.url)}</a></p>
      {/if}
    </div>
  </div>
</article>

{#if planning}
  <EntryDialog
    mealId={meal.id}
    date={today()}
    slot={MealSlot.Dinner}
    week={weekStart(today())}
    onclose={() => (planning = false)}
    onaddtolist={() => (planning = false)}
  />
{/if}

{#if sharing}
  <ShareMealDialog {meal} onclose={() => (sharing = false)} />
{/if}

{#if adding}
  {#if entry && servings === plannedServings(entry, app.members.length)}
    <AddToListDialog entries={[entry]} onclose={() => (adding = false)} />
  {:else}
    <AddToListDialog meal={{ row: meal, servings }} onclose={() => (adding = false)} />
  {/if}
{/if}

<style>
  .recipe {
    max-width: 1250px;
  }
  .back {
    display: inline-flex;
    align-items: center;
    gap: 0.2rem;
    font-size: 0.9rem;
    text-decoration: none;
    margin-bottom: 0.75rem;
  }
  .hero {
    display: grid;
    grid-template-columns: minmax(0, 5fr) minmax(0, 6fr);
    gap: 1.75rem;
    align-items: center;
    margin-bottom: 2rem;
  }
  .photo {
    aspect-ratio: 4 / 3;
    border-radius: var(--radius);
    overflow: hidden;
    max-height: 24rem;
  }
  .intro {
    display: grid;
    gap: 0.9rem;
  }
  .intro h1 {
    font-size: 2rem;
  }
  .intro p {
    margin: 0;
  }
  .times {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem 1.75rem;
    margin: 0;
  }
  .times dt {
    font-size: 0.75rem;
    text-transform: uppercase;
    letter-spacing: 0.06em;
    color: var(--muted);
    font-weight: 600;
  }
  .times dd {
    margin: 0;
    font-weight: 600;
    font-size: 1.05rem;
  }
  .chips {
    display: flex;
    flex-wrap: wrap;
    gap: 0.35rem;
  }
  .chips:empty {
    display: none;
  }
  .chip {
    font-size: 0.8rem;
  }
  .diet {
    background: color-mix(in srgb, var(--accent) 45%, var(--surface));
    color: var(--text);
  }
  .tag {
    background: var(--primary-soft);
    color: var(--text);
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
  }
  .columns {
    display: grid;
    grid-template-columns: minmax(17rem, 2fr) minmax(0, 3fr);
    gap: 2rem;
    align-items: start;
  }
  .ingredients {
    position: sticky;
    top: 1rem;
    max-height: calc(100vh - 2rem);
    overflow: auto;
    padding: 1rem 1.25rem 1.25rem;
  }
  .ing-head {
    display: flex;
    align-items: center;
    gap: 0.5rem;
    flex-wrap: wrap;
    margin-bottom: 0.25rem;
  }
  .stepper {
    display: flex;
    align-items: center;
    gap: 0.15rem;
  }
  .stepper input {
    width: 3.5rem;
    text-align: center;
    padding: 0.3rem 0.2rem;
  }
  .stepper .icon-btn {
    font-size: 1.3rem;
    line-height: 1;
  }
  .stepper .icon-btn:disabled {
    opacity: 0.4;
    cursor: default;
  }
  .linkish {
    border: 0;
    background: none;
    padding: 0;
    color: var(--primary);
    text-decoration: underline;
    cursor: pointer;
    font-size: inherit;
  }
  h3 {
    margin: 1rem 0 0.35rem;
  }
  .ingredients ul {
    list-style: none;
    margin: 0.5rem 0 0;
    padding: 0;
  }
  .ingredients li {
    display: grid;
    grid-template-columns: 5.5rem 1fr;
    gap: 0.6rem;
    padding: 0.35rem 0;
    border-bottom: 1px solid var(--border);
  }
  .ingredients li:last-child {
    border-bottom: 0;
  }
  .amount {
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    text-align: right;
  }
  .method {
    display: grid;
    gap: 2rem;
  }
  .method h2 {
    margin-bottom: 0.5rem;
  }
  ol {
    margin: 0.5rem 0 0;
    padding-left: 1.75rem;
    display: grid;
    gap: 0.9rem;
  }
  ol li {
    padding-left: 0.35rem;
    line-height: 1.6;
    font-size: 1.02rem;
    white-space: pre-line;
  }
  ol li::marker {
    font-weight: 700;
    color: var(--primary);
  }
  .notes {
    white-space: pre-line;
    margin: 0;
  }
  .source {
    display: flex;
    align-items: center;
    gap: 0.35rem;
    color: var(--muted);
    margin: 0;
  }
  @media (max-width: 900px) {
    .hero,
    .columns {
      grid-template-columns: minmax(0, 1fr);
    }
    .ingredients {
      position: static;
      max-height: none;
    }
  }
</style>
