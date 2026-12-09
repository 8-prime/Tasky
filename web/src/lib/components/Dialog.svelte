<script lang="ts">
  import type { Snippet } from 'svelte';

  /**
   * A modal built on `<dialog>`: focus stays inside, Escape closes it. The content is a form,
   * so Enter in a field submits.
   */
  let {
    title,
    onclose,
    onsubmit,
    children,
    actions,
    wide = false,
    xwide = false,
  }: {
    title: string;
    onclose: () => void;
    onsubmit?: () => void;
    children: Snippet;
    actions?: Snippet;
    wide?: boolean;
    /** Room for a picture beside the form (a scanned receipt). */
    xwide?: boolean;
  } = $props();

  let dialog: HTMLDialogElement;

  $effect(() => {
    dialog.showModal();
    return () => dialog.close();
  });
</script>

<dialog
  bind:this={dialog}
  class:wide
  class:xwide
  aria-labelledby="dialog-title"
  oncancel={(e) => {
    e.preventDefault();
    onclose();
  }}
  onclick={(e) => {
    if (e.target === dialog) onclose();
  }}
>
  <form
    method="dialog"
    onsubmit={(e) => {
      e.preventDefault();
      onsubmit?.();
    }}
  >
    <header>
      <h2 id="dialog-title">{title}</h2>
    </header>
    <div class="body">
      {@render children()}
    </div>
    {#if actions}
      <footer>
        {@render actions()}
      </footer>
    {/if}
  </form>
</dialog>

<style>
  dialog {
    border: 0;
    padding: 0;
    border-radius: 16px;
    background: var(--surface);
    color: var(--text);
    box-shadow: var(--shadow);
    width: min(30rem, calc(100vw - 2rem));
    max-height: calc(100vh - 2rem);
  }
  dialog.wide {
    width: min(44rem, calc(100vw - 2rem));
  }
  dialog.xwide {
    width: min(76rem, calc(100vw - 2rem));
  }
  dialog::backdrop {
    background: rgb(10 20 18 / 0.45);
  }
  form {
    display: flex;
    flex-direction: column;
    max-height: calc(100vh - 2rem);
  }
  header {
    padding: 1.25rem 1.5rem 0.5rem;
  }
  .body {
    padding: 0.5rem 1.5rem 1rem;
    overflow: auto;
    display: grid;
    gap: 0.85rem;
  }
  footer {
    display: flex;
    flex-wrap: wrap;
    justify-content: flex-end;
    gap: 0.5rem;
    padding: 0.75rem 1.25rem 1.1rem;
    border-top: 1px solid var(--border);
  }
</style>
