<script lang="ts">
  import Icon from '../../lib/components/Icon.svelte';
  import type { MealRow } from '../../lib/domain/rows';
  import { link } from '../../lib/router.svelte';

  /** Placeholder for the step-by-step cooking view (next PR). Opened by the meal page's Cook button. */
  let { meal }: { meal: MealRow } = $props();
</script>

<div class="page">
  <div class="page-header">
    <a class="icon-btn" href="/meals/{meal.id}" onclick={link} title="Back to the recipe"><Icon name="left" label="Back to the recipe" /></a>
    <h1>Cooking {meal.name}</h1>
  </div>
  <p class="empty">Cooking mode is coming soon: one step at a time, large text, and the screen kept on.</p>
</div>
