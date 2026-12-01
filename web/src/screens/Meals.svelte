<script lang="ts">
  import { app } from '../lib/app.svelte';
  import Dialog from '../lib/components/Dialog.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import { link, router } from '../lib/router.svelte';
  import MealEditor from './meals/MealEditor.svelte';

  let search = $state('');
  let searchInput = $state<HTMLInputElement>();
  const meals = $derived(app.db.meals);
  const filtered = $derived(
    search.trim() ? meals.filter((m) => m.name.toLowerCase().includes(search.trim().toLowerCase())) : meals,
  );
  const selected = $derived(meals.find((m) => m.id === router.segments[1]));

  let creating = $state(false);
  let newName = $state('');
  let newServings = $state(2);

  function create() {
    if (!newName.trim() || !(newServings >= 1 && newServings <= 1000)) return;
    const id = app.repo.createMeal(newName, Math.round(newServings));
    creating = false;
    newName = '';
    router.navigate(`/meals/${id}`);
  }

  function plural(n: number, one: string, many: string) {
    return `${n} ${n === 1 ? one : many}`;
  }

  function onkeydown(e: KeyboardEvent) {
    const t = e.target as HTMLElement;
    if (e.key === '/' && !['INPUT', 'TEXTAREA', 'SELECT'].includes(t.tagName)) {
      e.preventDefault();
      searchInput?.focus();
    }
  }
</script>

<svelte:window {onkeydown} />

<div class="layout">
  <aside aria-label="Meals">
    <div class="row head">
      <h2 class="grow">Meals</h2>
      <button class="btn filled" type="button" onclick={() => (creating = true)}><Icon name="plus" size={18} /> New meal</button>
    </div>
    <label class="search row">
      <Icon name="search" size={18} />
      <input bind:this={searchInput} bind:value={search} type="search" placeholder="Search meals (press /)" aria-label="Search meals" />
    </label>
    {#if meals.length === 0}
      <p class="empty small">No meals yet. Add the dishes you cook often, with their ingredients, to plan them and fill the list in one go.</p>
    {:else if filtered.length === 0}
      <p class="empty small">No meal matches “{search}”.</p>
    {/if}
    <ul>
      {#each filtered as m (m.id)}
        {@const n = app.db.ingredientsByMeal.get(m.id)?.length ?? 0}
        <li>
          <a href="/meals/{m.id}" onclick={link} aria-current={selected?.id === m.id ? 'page' : undefined}>
            <span class="name">{m.name}</span>
            <span class="muted small">{plural(m.default_servings, 'serving', 'servings')} · {plural(n, 'ingredient', 'ingredients')}</span>
          </a>
        </li>
      {/each}
    </ul>
  </aside>

  <section class="content">
    {#if selected}
      {#key selected.id}
        <MealEditor meal={selected} />
      {/key}
    {:else if meals.length > 0}
      <p class="empty">Pick a meal to see and edit its ingredients.</p>
    {/if}
  </section>
</div>

{#if creating}
  <Dialog title="New meal" onclose={() => (creating = false)} onsubmit={create}>
    <!-- svelte-ignore a11y_autofocus -->
    <label class="field">Name<input bind:value={newName} maxlength="200" autofocus /></label>
    <label class="field">
      Servings
      <input type="number" min="1" max="1000" bind:value={newServings} />
      <span class="help">The ingredient amounts are for this many servings.</span>
    </label>
    {#snippet actions()}
      <button type="button" class="btn" onclick={() => (creating = false)}>Cancel</button>
      <button type="submit" class="btn filled" disabled={!newName.trim()}>Create meal</button>
    {/snippet}
  </Dialog>
{/if}

<style>
  .layout {
    display: grid;
    grid-template-columns: 20rem minmax(0, 1fr);
    min-height: 100vh;
  }
  aside {
    border-right: 1px solid var(--border);
    padding: 1.25rem 0.75rem;
    display: flex;
    flex-direction: column;
    gap: 0.75rem;
  }
  .head {
    padding-left: 0.6rem;
  }
  .search {
    padding: 0 0.25rem 0 0.6rem;
    color: var(--muted);
  }
  ul {
    list-style: none;
    margin: 0;
    padding: 0;
    display: grid;
    gap: 0.1rem;
    overflow: auto;
  }
  ul a {
    display: grid;
    padding: 0.5rem 0.75rem;
    border-radius: var(--radius-sm);
    color: var(--text);
    text-decoration: none;
  }
  ul a:hover {
    background: var(--surface-2);
  }
  ul a[aria-current='page'] {
    background: var(--primary-soft);
  }
  .name {
    font-weight: 550;
  }
  .content {
    min-width: 0;
  }
  @media (max-width: 900px) {
    .layout {
      grid-template-columns: 1fr;
      min-height: 0;
    }
    aside {
      border-right: 0;
      border-bottom: 1px solid var(--border);
    }
    ul {
      max-height: 14rem;
    }
  }
</style>
