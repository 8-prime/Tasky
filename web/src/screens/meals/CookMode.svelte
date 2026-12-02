<script lang="ts">
  import { app } from '../../lib/app.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import TimerBar from '../../lib/components/TimerBar.svelte';
  import { cookSteps, matchStepIngredients, textRuns } from '../../lib/domain/cooking';
  import { formatDuration } from '../../lib/domain/kitchenTimers';
  import { groupBySection, scaledAmount } from '../../lib/domain/recipe';
  import type { MealIngredientRow, MealRow } from '../../lib/domain/rows';
  import { timers } from '../../lib/kitchenTimers.svelte';
  import { link, router } from '../../lib/router.svelte';
  import { keepScreenOn } from '../../lib/wakeLock';

  /**
   * Cooking mode at `/meals/<id>/cook?servings=N`: gather the ingredients, then one step per
   * screen with the ingredients it uses and timers for the durations it mentions.
   */
  let { meal }: { meal: MealRow } = $props();

  const db = $derived(app.db);
  const servings = $derived.by(() => {
    const q = Number(router.query.get('servings'));
    return Number.isInteger(q) && q >= 1 && q <= 1000 ? q : meal.default_servings;
  });
  const factor = $derived(servings / Math.max(meal.default_servings, 1));
  const recipeHref = $derived(`/meals/${meal.id}${servings !== meal.default_servings ? `?servings=${servings}` : ''}`);

  const ingredients = $derived(db.ingredientsByMeal.get(meal.id) ?? []);
  const groups = $derived(groupBySection(ingredients));
  const itemName = (i: MealIngredientRow) => db.items.get(i.item_id)?.name ?? '?';
  const amount = (i: MealIngredientRow) => scaledAmount(i.amount, i.unit, factor > 0 ? factor : 1);
  const candidates = $derived(ingredients.map((i) => ({ id: i.id, name: itemName(i), section: i.section })));

  const steps = $derived(cookSteps(meal.steps ?? []));

  let phase = $state<'gather' | 'cook' | 'done'>('gather');
  let index = $state(0);
  let have = $state(new Set<string>());
  let overview = $state(false);

  const current = $derived(steps[Math.min(index, steps.length - 1)]);
  const uses = $derived.by(() => {
    if (!current) return [];
    const ids = matchStepIngredients(current.text, candidates, current.section);
    return ids.map((id) => ingredients.find((i) => i.id === id)!).filter(Boolean);
  });
  const progress = $derived(phase === 'done' ? 1 : phase === 'gather' || !steps.length ? 0 : (index + 1) / steps.length);

  function toggle(id: string) {
    const next = new Set(have);
    if (next.has(id)) next.delete(id);
    else next.add(id);
    have = next;
  }

  function start() {
    index = 0;
    phase = steps.length ? 'cook' : 'done';
  }

  function next() {
    if (phase === 'gather') return start();
    if (phase !== 'cook') return;
    if (index < steps.length - 1) index++;
    else phase = 'done';
  }

  function back() {
    if (phase === 'done') {
      phase = steps.length ? 'cook' : 'gather';
      index = steps.length - 1;
    } else if (phase === 'cook') {
      if (index > 0) index--;
      else phase = 'gather';
    }
  }

  function jump(i: number) {
    index = i;
    phase = 'cook';
    overview = false;
  }

  const exit = () => router.navigate(recipeHref);

  function onkeydown(e: KeyboardEvent) {
    if (e.altKey || e.ctrlKey || e.metaKey || e.defaultPrevented) return;
    const t = e.target as HTMLElement;
    if (t.closest('input, textarea, select, [contenteditable], dialog')) return;
    if (e.key === 'Escape') {
      e.preventDefault();
      if (overview) overview = false;
      else exit();
      return;
    }
    // Keys below would also act on a focused checkbox in the gather list.
    if (phase === 'gather' && e.key !== 'ArrowRight') return;
    if (e.key === 'ArrowRight' || e.key === ' ') {
      e.preventDefault();
      next();
    } else if (e.key === 'ArrowLeft' || e.key === 'Backspace') {
      e.preventDefault();
      back();
    }
  }

  // Swipe left / right on touch screens.
  let touch: { x: number; y: number } | undefined;
  function ontouchstart(e: TouchEvent) {
    touch = e.touches.length === 1 ? { x: e.touches[0].clientX, y: e.touches[0].clientY } : undefined;
  }
  function ontouchend(e: TouchEvent) {
    if (!touch || phase === 'gather') return;
    const dx = e.changedTouches[0].clientX - touch.x;
    const dy = e.changedTouches[0].clientY - touch.y;
    touch = undefined;
    if (Math.abs(dx) < 60 || Math.abs(dx) < Math.abs(dy) * 1.5) return;
    if (dx < 0) next();
    else back();
  }

  $effect(() => keepScreenOn());

  // Move focus to the step so screen readers read it and Space doesn't re-press a button.
  let stage: HTMLElement | undefined = $state();
  $effect(() => {
    void index;
    void phase;
    stage?.focus({ preventScroll: true });
  });

  $effect(() => {
    document.title = `Cooking ${meal.name}`;
  });
</script>

<svelte:window {onkeydown} />

<!-- Swipes are a shortcut; the Back/Next buttons and arrow keys do the same. -->
<!-- svelte-ignore a11y_no_static_element_interactions -->
<div class="cook" ontouchstart={ontouchstart} ontouchend={ontouchend}>
  <header class="top">
    <a class="icon-btn" href={recipeHref} onclick={link} title="Leave cooking mode (Esc)"><Icon name="close" label="Leave cooking mode" /></a>
    <div class="grow title">
      <h1>{meal.name}</h1>
      <span class="muted small">{servings} {servings === 1 ? 'serving' : 'servings'}</span>
    </div>
    {#if steps.length}
      <button class="btn outlined" type="button" onclick={() => (overview = !overview)} aria-expanded={overview} aria-controls="cook-overview">
        <Icon name="checklist" size={18} /> All steps
      </button>
    {/if}
  </header>

  <div class="progress" role="progressbar" aria-label="Progress" aria-valuemin={0} aria-valuemax={steps.length} aria-valuenow={phase === 'cook' ? index + 1 : phase === 'done' ? steps.length : 0}>
    <div class="bar" style:width="{progress * 100}%"></div>
  </div>

  <div class="body" class:with-overview={overview}>
    <main class="stage" tabindex="-1" bind:this={stage} aria-live="polite">
      {#if phase === 'gather'}
        <h2 class="kicker">Get everything ready</h2>
        {#if ingredients.length === 0}
          <p class="muted">This recipe has no ingredients listed.</p>
        {:else}
          <p class="muted">{have.size} of {ingredients.length} at hand</p>
          <div class="gather">
            {#each groups as g (g.title ?? '')}
              <section>
                {#if g.title}<h3>{g.title}</h3>{/if}
                <ul class="checklist">
                  {#each g.items as i (i.id)}
                    <li>
                      <label class:have={have.has(i.id)}>
                        <input type="checkbox" checked={have.has(i.id)} onchange={() => toggle(i.id)} />
                        <span class="amount">{amount(i)}</span>
                        <span>{itemName(i)}{#if i.note}<span class="muted">{`, ${i.note}`}</span>{/if}</span>
                      </label>
                    </li>
                  {/each}
                </ul>
              </section>
            {/each}
          </div>
        {/if}
      {:else if phase === 'cook' && current}
        <p class="kicker">
          Step {index + 1} of {steps.length}{#if current.parts > 1}<span class="muted"> · part {current.part + 1} of {current.parts} of step {current.step + 1}</span>{/if}
        </p>
        {#if current.section}<h2 class="section">{current.section}</h2>{/if}
        <div class="step-grid" class:no-uses={uses.length === 0}>
          <p class="step-text">
            {#each textRuns(current.text) as r, n (n)}{#if r.duration}{@const d = r.duration}<button
                  class="timer-chip"
                  type="button"
                  onclick={() => timers.start(d.name || formatDuration(d.seconds), d.seconds, meal.id)}
                  title="Start a {formatDuration(d.seconds)} timer{d.name ? `: ${d.name}` : ''}"
                  ><Icon name="clock" size={20} />{r.text}</button
                >{:else}{r.text}{/if}{/each}
          </p>
          {#if uses.length}
            <aside class="uses card" aria-label="Ingredients for this step">
              <h3>You need</h3>
              <ul>
                {#each uses as i (i.id)}
                  <li><span class="amount">{amount(i)}</span><span>{itemName(i)}{#if i.note}<span class="muted">{`, ${i.note}`}</span>{/if}</span></li>
                {/each}
              </ul>
            </aside>
          {/if}
        </div>
      {:else}
        <div class="done">
          <Icon name="check" size={64} />
          <h2>Done. Enjoy your meal!</h2>
          <div class="row">
            <a class="btn filled" href={recipeHref} onclick={link}>Back to the recipe</a>
            {#if steps.length}<button class="btn outlined" type="button" onclick={() => jump(0)}>Start over</button>{/if}
          </div>
        </div>
      {/if}
    </main>

    {#if overview}
      <nav id="cook-overview" class="overview card" aria-label="All steps">
        <ol>
          {#each steps as s, i (i)}
            {#if s.section && s.section !== steps[i - 1]?.section}<li class="ov-section" aria-hidden="true">{s.section}</li>{/if}
            <li>
              <button type="button" class:current={phase === 'cook' && i === index} class:past={phase === 'done' || (phase === 'cook' && i < index)} onclick={() => jump(i)}>
                <span class="n">{i + 1}</span><span class="t">{s.text}</span>
              </button>
            </li>
          {/each}
        </ol>
      </nav>
    {/if}
  </div>

  <div class="dock">
    <TimerBar />
    <nav class="nav" aria-label="Step navigation">
      <button class="btn outlined big" type="button" onclick={back} disabled={phase === 'gather'} title="Back (← or Backspace)">
        <Icon name="left" /> Back
      </button>
      <span class="hint muted small">← → or swipe · Esc to leave</span>
      {#if phase === 'gather'}
        <button class="btn filled big" type="button" onclick={start}>Start cooking <Icon name="right" /></button>
      {:else if phase === 'cook'}
        <button class="btn filled big" type="button" onclick={next} title="Next (→ or Space)">
          {index === steps.length - 1 ? 'Finish' : 'Next'} <Icon name="right" />
        </button>
      {:else}
        <a class="btn filled big" href={recipeHref} onclick={link}>Close</a>
      {/if}
    </nav>
  </div>
</div>

<style>
  .cook {
    display: flex;
    flex-direction: column;
    min-height: 100vh;
    max-width: 1400px;
    margin: 0 auto;
    padding: 0.75rem clamp(0.75rem, 2.5vw, 2rem) 0;
  }
  .top {
    display: flex;
    align-items: center;
    gap: 0.75rem;
  }
  .title {
    display: flex;
    align-items: baseline;
    gap: 0.75rem;
    min-width: 0;
  }
  .title h1 {
    font-size: 1.25rem;
    margin: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .progress {
    height: 6px;
    border-radius: 3px;
    background: var(--primary-soft);
    margin: 0.75rem 0 0;
    overflow: hidden;
  }
  .bar {
    height: 100%;
    background: var(--primary);
    transition: width 0.25s ease;
  }
  .body {
    flex: 1;
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 1.5rem;
    padding: clamp(1rem, 3vh, 2.5rem) 0 1rem;
  }
  .body.with-overview {
    grid-template-columns: minmax(0, 1fr) minmax(16rem, 22rem);
  }
  .stage {
    outline: none;
    min-width: 0;
  }
  .kicker {
    margin: 0 0 0.5rem;
    font-size: 0.95rem;
    font-weight: 700;
    letter-spacing: 0.04em;
    text-transform: uppercase;
    color: var(--primary);
  }
  .section {
    font-size: clamp(1.3rem, 2.2vw, 1.75rem);
    margin: 0 0 1rem;
  }
  .step-grid {
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(14rem, 20rem);
    gap: 2rem;
    align-items: start;
  }
  .step-grid.no-uses {
    grid-template-columns: minmax(0, 1fr);
  }
  .step-text {
    margin: 0;
    font-size: clamp(1.5rem, 1rem + 1.6vw, 2.4rem);
    line-height: 1.45;
    white-space: pre-line;
    max-width: 40ch;
  }
  .timer-chip {
    display: inline-flex;
    align-items: center;
    gap: 0.25em;
    font: inherit;
    font-weight: 700;
    color: var(--on-accent);
    background: var(--accent);
    border: 0;
    border-radius: 0.5em;
    padding: 0 0.35em;
    margin: 0 0.05em;
    cursor: pointer;
    line-height: 1.3;
  }
  .timer-chip:hover {
    filter: brightness(0.95);
  }
  .uses {
    padding: 1rem 1.25rem;
  }
  .uses h3 {
    margin: 0 0 0.5rem;
  }
  .uses ul,
  .checklist {
    list-style: none;
    margin: 0;
    padding: 0;
  }
  .uses li {
    display: grid;
    grid-template-columns: 5rem 1fr;
    gap: 0.6rem;
    padding: 0.4rem 0;
    font-size: 1.15rem;
    border-bottom: 1px solid var(--border);
  }
  .uses li:last-child {
    border-bottom: 0;
  }
  .amount {
    font-weight: 700;
    font-variant-numeric: tabular-nums;
    text-align: right;
  }
  .gather {
    columns: 2 22rem;
    column-gap: 2.5rem;
  }
  .gather section {
    break-inside: avoid;
    margin-bottom: 1rem;
  }
  .gather h3 {
    margin: 0.5rem 0 0.25rem;
  }
  .checklist label {
    display: grid;
    grid-template-columns: auto 5.5rem 1fr;
    align-items: center;
    gap: 0.75rem;
    padding: 0.55rem 0.25rem;
    font-size: 1.2rem;
    border-bottom: 1px solid var(--border);
    cursor: pointer;
  }
  .checklist input {
    width: 1.4rem;
    height: 1.4rem;
    accent-color: var(--primary);
  }
  .checklist label.have > span {
    text-decoration: line-through;
    color: var(--muted);
  }
  .done {
    display: grid;
    justify-items: center;
    gap: 1rem;
    text-align: center;
    padding-top: 8vh;
    color: var(--primary);
  }
  .done h2 {
    font-size: 2rem;
    color: var(--text);
  }
  .row {
    display: flex;
    gap: 0.75rem;
    flex-wrap: wrap;
    justify-content: center;
  }
  .overview {
    padding: 0.5rem;
    max-height: calc(100vh - 14rem);
    overflow: auto;
    align-self: start;
  }
  .overview ol {
    list-style: none;
    margin: 0;
    padding: 0;
  }
  .ov-section {
    font-weight: 700;
    font-size: 0.85rem;
    padding: 0.6rem 0.5rem 0.2rem;
    color: var(--muted);
  }
  .overview button {
    display: flex;
    gap: 0.6rem;
    width: 100%;
    text-align: left;
    padding: 0.5rem;
    border: 0;
    border-radius: var(--radius-sm);
    background: none;
    color: inherit;
    font: inherit;
    cursor: pointer;
  }
  .overview button:hover {
    background: var(--primary-soft);
  }
  .overview button.current {
    background: var(--primary);
    color: var(--on-primary);
  }
  .overview button.past .t {
    color: var(--muted);
  }
  .overview .n {
    font-weight: 700;
    min-width: 1.5rem;
    text-align: right;
  }
  .overview .t {
    display: -webkit-box;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .dock {
    position: sticky;
    bottom: 0;
    display: grid;
    gap: 0.6rem;
    padding: 0.75rem 0 1rem;
    background: linear-gradient(transparent, var(--bg) 1.25rem);
  }
  .nav {
    display: flex;
    align-items: center;
    gap: 1rem;
  }
  .hint {
    flex: 1;
    text-align: center;
  }
  .big {
    font-size: 1.15rem;
    padding: 0.8rem 1.4rem;
    min-width: 9rem;
    justify-content: center;
  }
  @media (max-width: 1000px) {
    .step-grid {
      grid-template-columns: minmax(0, 1fr);
    }
    .body.with-overview {
      grid-template-columns: minmax(0, 1fr);
    }
    .overview {
      order: -1;
      max-height: 40vh;
    }
  }
  @media (hover: none) {
    .hint {
      visibility: hidden;
    }
  }
</style>
