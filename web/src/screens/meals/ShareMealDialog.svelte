<script lang="ts">
  import type { MealShareResponse } from '../../lib/api/tasky-api';
  import { app, errorMessage } from '../../lib/app.svelte';
  import { copyText } from '../../lib/clipboard';
  import Dialog from '../../lib/components/Dialog.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import type { MealRow } from '../../lib/domain/rows';

  /** Creates a share code for a meal; another household on this server redeems it for a copy. */
  let { meal, onclose }: { meal: MealRow; onclose: () => void } = $props();

  let share = $state<MealShareResponse | undefined>(undefined);
  let error = $state<string | undefined>(undefined);

  $effect(() => {
    app.shareMeal(meal.id).then(
      (s) => (share = s),
      (e) => (error = errorMessage(e)),
    );
  });

  const expires = $derived(share ? new Intl.DateTimeFormat(undefined, { dateStyle: 'medium' }).format(share.expires_at_ms) : '');
  const text = $derived(
    share ? `Add “${meal.name}” to your meals in Tasky (${location.origin}): Meals → New meal → Add a shared recipe, code ${share.code}` : '',
  );
</script>

<Dialog title="Share “{meal.name}”" {onclose}>
  {#if error}
    <p class="error">{error}</p>
  {:else if !share}
    <p class="muted">Creating a share code…</p>
  {:else}
    <p class="code">{share.code}</p>
    <p class="help">
      Another household on this server enters this code under New meal → Add a shared recipe and gets its own copy of the recipe as it is then.
      Later changes on either side stay separate. The code works until {expires}.
    </p>
  {/if}
  {#snippet actions()}
    <button type="button" class="btn" onclick={onclose}>Close</button>
    <button type="button" class="btn filled" disabled={!share} onclick={() => copyText(text, 'Share code copied')}><Icon name="copy" size={18} /> Copy</button>
  {/snippet}
</Dialog>

<style>
  .code {
    font-size: 1.8rem;
    font-weight: 700;
    letter-spacing: 0.12em;
    font-family: ui-monospace, monospace;
  }
  .error {
    color: var(--error);
  }
</style>
