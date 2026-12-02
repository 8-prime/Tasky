<script lang="ts">
  import { RecipeDifficulty } from '../../lib/api/tasky-api';
  import { app } from '../../lib/app.svelte';
  import ChipInput from '../../lib/components/ChipInput.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import MealImage from '../../lib/components/MealImage.svelte';
  import { dialogs } from '../../lib/dialogs.svelte';
  import { DIETS, DIET_LABELS, DIFFICULTIES, DIFFICULTY_LABELS, filterOptions, formatMinutes } from '../../lib/domain/mealFilter';
  import {
    COURSE_SUGGESTIONS,
    draftDirty,
    draftFromMeal,
    emptyDraft,
    hasErrors,
    newKey,
    validateDraft,
    type MealDraft,
  } from '../../lib/domain/recipe';
  import type { MealRow } from '../../lib/domain/rows';
  import { link, router } from '../../lib/router.svelte';
  import IngredientsEditor from './IngredientsEditor.svelte';
  import StepsEditor from './StepsEditor.svelte';

  /**
   * The recipe editor, a full page at /meals/new and /meals/<id>/edit. The form is saved as a
   * whole, but only what changed since it was opened is sent (see `mealChanges`), so someone
   * else's concurrent edits to other fields survive.
   */
  let { meal }: { meal?: MealRow } = $props();

  // The form as it was opened. Not reactive on purpose: remote edits don't reset the form.
  // svelte-ignore state_referenced_locally
  const base: MealDraft = meal ? draftFromMeal(meal, app.db.ingredientsByMeal.get(meal.id) ?? [], app.db.items) : emptyDraft();
  const start = (): MealDraft => {
    const d: MealDraft = JSON.parse(JSON.stringify(base));
    if (d.steps.length === 0) d.steps.push({ key: newKey(), text: '', section: '' });
    return d;
  };
  let draft = $state(start());

  const errors = $derived(validateDraft(draft));
  const dirty = $derived(meal ? draftDirty(base, draft) : draftDirty(emptyDraft(), draft));
  let tried = $state(false);
  const show = (msg: string | undefined) => (tried ? msg : undefined);

  const options = $derived(filterOptions(app.db.meals));
  const courseSuggestions = $derived([...new Set([...COURSE_SUGGESTIONS, ...options.course])]);
  const sections = $derived(
    [...new Set([...draft.ingredients.map((i) => i.section.trim()), ...draft.steps.map((s) => s.section.trim())])].filter(Boolean),
  );
  const total = $derived.by(() => {
    const p = Number(draft.prep.trim() || NaN);
    const c = Number(draft.cook.trim() || NaN);
    if (Number.isNaN(p) && Number.isNaN(c)) return undefined;
    const t = (Number.isNaN(p) ? 0 : p) + (Number.isNaN(c) ? 0 : c);
    return Number.isInteger(t) && t >= 0 ? t : undefined;
  });

  let saved = false;

  function save(e?: Event) {
    e?.preventDefault();
    tried = true;
    if (hasErrors(errors)) {
      app.toast('Check the highlighted fields.', 'error');
      return;
    }
    saved = true;
    if (meal) {
      app.repo.saveMealDraft(meal, base, draft);
      app.toast('Meal saved');
      router.navigate(`/meals/${meal.id}`, { replace: true });
    } else {
      const id = app.repo.createMealFromDraft(draft);
      app.toast('Meal created');
      router.navigate(`/meals/${id}`, { replace: true });
    }
  }

  async function cancel() {
    if (dirty && !(await dialogs.confirm({ title: 'Discard your changes?', confirm: 'Discard' }))) return;
    saved = true;
    router.navigate(meal ? `/meals/${meal.id}` : '/meals');
  }

  function onkeydown(e: KeyboardEvent) {
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 's') {
      e.preventDefault();
      save();
    }
  }

  function onbeforeunload(e: BeforeUnloadEvent) {
    if (dirty && !saved) e.preventDefault();
  }

  function toggleDiet(d: (typeof DIETS)[number]) {
    draft.diets = draft.diets.includes(d) ? draft.diets.filter((x) => x !== d) : [...draft.diets, d];
  }
</script>

<svelte:window {onkeydown} {onbeforeunload} />

<form class="page editor" onsubmit={save} novalidate>
  <div class="page-header sticky">
    <a class="icon-btn" href={meal ? `/meals/${meal.id}` : '/meals'} onclick={(e) => { e.preventDefault(); void cancel(); }} title="Back">
      <Icon name="left" label="Back" />
    </a>
    <h1>{meal ? `Edit ${meal.name}` : 'New meal'}</h1>
    {#if dirty}<span class="muted small">Unsaved changes</span>{/if}
    <button class="btn" type="button" onclick={cancel}>Cancel</button>
    <button class="btn filled" type="submit" disabled={meal && !dirty} title="Save (Ctrl+S)">{meal ? 'Save' : 'Create meal'}</button>
  </div>

  <section class="card block details" aria-label="Details">
    <div class="fields">
      <label class="field name">
        Name
        <!-- svelte-ignore a11y_autofocus -->
        <input bind:value={draft.name} maxlength="200" aria-invalid={!!show(errors.name)} autofocus={!meal} placeholder="e.g. Lasagne" />
        {#if show(errors.name)}<span class="error-text">{errors.name}</span>{/if}
      </label>
      <div class="trio">
        <label class="field">
          Servings
          <input bind:value={draft.servings} inputmode="numeric" aria-invalid={!!show(errors.servings) || !!errors.servings} />
        </label>
        <label class="field">
          Prep (min)
          <input bind:value={draft.prep} inputmode="numeric" aria-invalid={!!errors.prep} />
        </label>
        <label class="field">
          Cook (min)
          <input bind:value={draft.cook} inputmode="numeric" aria-invalid={!!errors.cook} />
        </label>
        <div class="total muted small">{total != null ? `Total ${formatMinutes(total)}` : ''}</div>
      </div>
      {#if errors.servings || errors.prep || errors.cook}
        <span class="error-text">{errors.servings ? `Servings: ${errors.servings}` : ''} {errors.prep || errors.cook ? 'Times are whole minutes.' : ''}</span>
      {/if}

      <div class="field">
        <span id="difficulty-label">Difficulty</span>
        <div class="segmented" role="radiogroup" aria-labelledby="difficulty-label">
          <button type="button" role="radio" aria-checked={draft.difficulty == null} onclick={() => (draft.difficulty = undefined)}>Not set</button>
          {#each DIFFICULTIES as d (d)}
            <button type="button" role="radio" aria-checked={draft.difficulty === d} onclick={() => (draft.difficulty = d as RecipeDifficulty)}>{DIFFICULTY_LABELS[d]}</button>
          {/each}
        </div>
      </div>

      <div class="field">
        <span id="diet-label">Diets</span>
        <div class="toggles" role="group" aria-labelledby="diet-label">
          {#each DIETS as d (d)}
            <button type="button" class="toggle" aria-pressed={draft.diets.includes(d)} onclick={() => toggleDiet(d)}>
              {#if draft.diets.includes(d)}<Icon name="check" size={14} />{/if}{DIET_LABELS[d]}
            </button>
          {/each}
        </div>
      </div>

      <ChipInput bind:values={draft.course} label="Course" suggestions={courseSuggestions} quick placeholder="Main, Side, …" />

      <div class="pair">
        <label class="field">
          Cuisine
          <input bind:value={draft.cuisine} list="cuisine-options" maxlength="64" autocomplete="off" placeholder="e.g. Italian" />
          <datalist id="cuisine-options">
            {#each options.cuisine as c (c)}<option value={c}></option>{/each}
          </datalist>
        </label>
        <ChipInput bind:values={draft.tags} label="Tags" suggestions={options.tags} placeholder="kid-friendly, meal prep…" />
      </div>
    </div>

    <div class="side">
      <div class="preview"><MealImage url={draft.imageUrl.trim() || undefined} name={draft.name || '?'} /></div>
      <label class="field">
        Image link
        <input bind:value={draft.imageUrl} type="url" maxlength="2000" placeholder="https://…/photo.jpg" />
        <span class="help">A link to a picture of the dish; Tasky doesn’t store images.</span>
      </label>
      <label class="field">
        Recipe source
        <input bind:value={draft.url} type="url" maxlength="2000" placeholder="https://…" />
      </label>
    </div>
  </section>

  <section class="block" aria-labelledby="ing-title">
    <h2 id="ing-title">Ingredients</h2>
    <p class="help">For {draft.servings || '?'} servings; scaled when planned for more or fewer.</p>
    <IngredientsEditor bind:ingredients={draft.ingredients} {sections} invalid={tried ? errors.ingredients : new Set()} />
  </section>

  <section class="block" aria-labelledby="steps-title">
    <h2 id="steps-title">Steps</h2>
    {#if errors.steps}<p class="error-text">{errors.steps}</p>{/if}
    <StepsEditor bind:steps={draft.steps} {sections} />
  </section>

  <section class="block" aria-labelledby="notes-title">
    <h2 id="notes-title"><label for="notes">Notes</label></h2>
    <textarea id="notes" bind:value={draft.notes} rows="4" maxlength="10000" placeholder="Tips, variations, what to serve it with…"></textarea>
  </section>
  <p class="help keys"><kbd>Ctrl</kbd>+<kbd>S</kbd> saves.{#if meal} <a href="/meals/{meal.id}" onclick={link}>Back to the recipe</a>{/if}</p>
</form>

<style>
  .editor {
    max-width: 1150px;
  }
  .sticky {
    position: sticky;
    top: 0;
    z-index: 5;
    background: var(--bg);
    padding: 0.75rem 0;
    margin: -0.75rem 0 0.75rem;
    border-bottom: 1px solid var(--border);
  }
  .block {
    margin-bottom: 2rem;
  }
  .block > h2 {
    margin-bottom: 0.25rem;
  }
  .block > .help {
    margin-bottom: 0.75rem;
  }
  .details {
    display: grid;
    grid-template-columns: minmax(0, 3fr) minmax(14rem, 1.4fr);
    gap: 1.5rem;
    padding: 1.25rem;
  }
  .fields,
  .side {
    display: grid;
    gap: 0.9rem;
    align-content: start;
  }
  .name input {
    font-size: 1.15rem !important;
    font-weight: 600 !important;
  }
  .trio {
    display: grid;
    grid-template-columns: repeat(3, 6.5rem) 1fr;
    gap: 0.75rem;
    align-items: end;
  }
  .total {
    padding-bottom: 0.55rem;
  }
  .pair {
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(0, 1.5fr);
    gap: 0.75rem;
    align-items: start;
  }
  .segmented {
    display: inline-flex;
    border: 1px solid var(--border);
    border-radius: 999px;
    overflow: hidden;
    width: fit-content;
  }
  .segmented button {
    border: 0;
    background: var(--surface);
    padding: 0.35rem 0.9rem;
    cursor: pointer;
    font-weight: 550;
    color: var(--text);
  }
  .segmented button + button {
    border-left: 1px solid var(--border);
  }
  .segmented button[aria-checked='true'] {
    background: var(--primary);
    color: var(--on-primary);
  }
  .toggles {
    display: flex;
    flex-wrap: wrap;
    gap: 0.35rem;
  }
  .toggle {
    display: inline-flex;
    align-items: center;
    gap: 0.25rem;
    border: 1px solid var(--border);
    background: var(--surface);
    color: var(--text);
    border-radius: 999px;
    padding: 0.25rem 0.75rem;
    cursor: pointer;
    font-weight: 550;
    font-size: 0.9rem;
  }
  .toggle[aria-pressed='true'] {
    background: var(--accent);
    border-color: var(--accent);
    color: var(--on-accent);
  }
  .preview {
    aspect-ratio: 4 / 3;
    border-radius: var(--radius-sm);
    overflow: hidden;
  }
  .keys {
    margin-top: -1rem;
  }
  @media (max-width: 900px) {
    .details,
    .pair {
      grid-template-columns: minmax(0, 1fr);
    }
    .trio {
      grid-template-columns: repeat(3, 1fr);
    }
  }
</style>
