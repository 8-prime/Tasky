<script lang="ts">
  import { app, errorMessage } from '../../lib/app.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import { dialogs } from '../../lib/dialogs.svelte';
  import { router } from '../../lib/router.svelte';

  /**
   * "New meal" as a split button: the main part opens a blank recipe, the arrow a menu of other
   * ways to start one. "Import from URL" joins the menu once the server can parse recipe pages.
   */
  const OPTIONS: Array<{ label: string; help: string; run: () => void }> = [
    { label: 'Blank meal', help: 'Type or paste the recipe yourself', run: () => router.navigate('/meals/new') },
    { label: 'Add a shared recipe', help: 'Copy a recipe another household shared with you', run: () => void addShared() },
  ];

  /** Asks for a share code and opens the copy it made. */
  async function addShared() {
    const code = await dialogs.prompt({
      title: 'Add a shared recipe',
      label: 'Share code',
      confirm: 'Add',
      help: 'The code another household got from Share on a recipe, e.g. ABCD-1234. You get your own copy to change as you like.',
      maxLength: 20,
    });
    if (!code?.trim()) return;
    try {
      const copy = await app.redeemMealShare(code);
      app.toast(`Added “${copy.name}”`);
      router.navigate(`/meals/${copy.meal_id}`);
    } catch (e) {
      app.toast(errorMessage(e), 'error');
    }
  }

  let open = $state(false);
  let root = $state<HTMLElement>();

  function onclick(e: MouseEvent) {
    if (open && root && !root.contains(e.target as Node)) open = false;
  }
  function onkeydown(e: KeyboardEvent) {
    if (open && e.key === 'Escape') open = false;
  }
</script>

<svelte:window {onclick} {onkeydown} />

<div class="split" bind:this={root}>
  <button class="btn filled main" type="button" onclick={() => router.navigate('/meals/new')}><Icon name="plus" size={18} /> New meal</button>
  <button class="btn filled arrow" type="button" aria-haspopup="menu" aria-expanded={open} onclick={() => (open = !open)} title="More ways to add a meal">
    <Icon name="down" size={16} label="More ways to add a meal" />
  </button>
  {#if open}
    <div class="menu card" role="menu">
      {#each OPTIONS as o (o.label)}
        <button
          type="button"
          role="menuitem"
          onclick={() => {
            open = false;
            o.run();
          }}
        >
          <strong>{o.label}</strong>
          <span class="muted small">{o.help}</span>
        </button>
      {/each}
    </div>
  {/if}
</div>

<style>
  .split {
    position: relative;
    display: inline-flex;
  }
  .main {
    border-radius: 999px 0 0 999px;
    padding-right: 0.75rem;
  }
  .arrow {
    border-radius: 0 999px 999px 0;
    padding: 0 0.55rem 0 0.45rem;
    border-left: 1px solid color-mix(in srgb, var(--on-primary) 35%, transparent);
  }
  .menu {
    position: absolute;
    right: 0;
    top: calc(100% + 0.35rem);
    z-index: 20;
    min-width: 15rem;
    padding: 0.3rem;
    box-shadow: var(--shadow);
  }
  .menu button {
    display: grid;
    width: 100%;
    text-align: left;
    gap: 0.1rem;
    padding: 0.5rem 0.7rem;
    border: 0;
    border-radius: var(--radius-sm);
    background: transparent;
    cursor: pointer;
  }
  .menu button:hover,
  .menu button:focus-visible {
    background: var(--surface-2);
  }
</style>
