<script lang="ts">
  import { app } from '../lib/app.svelte';
  import { router } from '../lib/router.svelte';
  import Catalog from './meals/Catalog.svelte';
  import CookMode from './meals/CookMode.svelte';
  import MealEditor from './meals/MealEditor.svelte';
  import MealPage from './meals/MealPage.svelte';

  // /meals, /meals/new, /meals/<id>, /meals/<id>/edit, /meals/<id>/cook
  const id = $derived(router.segments[1]);
  const view = $derived(router.segments[2]);
  const meal = $derived(id && id !== 'new' ? app.db.mealsById.get(id) : undefined);
</script>

{#if !id}
  <Catalog />
{:else if id === 'new'}
  <MealEditor />
{:else if !meal}
  <div class="page">
    <p class="empty">This meal doesn’t exist (anymore). <a href="/meals" onclick={(e) => { e.preventDefault(); router.navigate('/meals'); }}>Back to meals</a></p>
  </div>
{:else if view === 'edit'}
  {#key meal.id}<MealEditor {meal} />{/key}
{:else if view === 'cook'}
  <CookMode {meal} />
{:else}
  {#key meal.id}<MealPage {meal} />{/key}
{/if}
