<script lang="ts">
  import { toasts } from '../toasts.svelte';
  import Icon from './Icon.svelte';

  /** Ctrl/Cmd+Z runs the undo toast's action, unless the user is editing text. */
  function onKeydown(e: KeyboardEvent) {
    if (e.key.toLowerCase() !== 'z' || !(e.ctrlKey || e.metaKey) || e.shiftKey || e.altKey) return;
    const target = e.target as HTMLElement | null;
    if (target?.closest('input, textarea, select, [contenteditable]')) return;
    const undo = [...toasts.items].reverse().find((t) => t.action);
    if (!undo) return;
    e.preventDefault();
    toasts.act(undo.id);
  }
</script>

<svelte:window onkeydown={onKeydown} />

<div class="toasts" role="status" aria-live="polite">
  {#each toasts.items as t (t.id)}
    <div class="toast" class:error={t.kind === 'error'}>
      <span class="grow">{t.text}</span>
      {#if t.action}
        <button class="action" type="button" onclick={() => toasts.act(t.id)}>{t.action.label}</button>
      {/if}
      <button class="icon-btn" type="button" onclick={() => toasts.dismiss(t.id)}><Icon name="close" size={16} label="Dismiss" /></button>
    </div>
  {/each}
</div>

<style>
  .toasts {
    position: fixed;
    bottom: 1rem;
    left: 50%;
    transform: translateX(-50%);
    display: grid;
    gap: 0.5rem;
    z-index: 50;
    width: min(28rem, calc(100vw - 2rem));
  }
  .toast {
    display: flex;
    align-items: center;
    gap: 0.5rem;
    padding: 0.4rem 0.4rem 0.4rem 1rem;
    border-radius: var(--radius);
    background: var(--text);
    color: var(--bg);
    box-shadow: var(--shadow);
  }
  .toast .icon-btn {
    color: inherit;
  }
  .action {
    border: none;
    background: none;
    color: inherit;
    font: inherit;
    font-weight: 600;
    text-transform: uppercase;
    letter-spacing: 0.04em;
    padding: 0.4rem 0.6rem;
    border-radius: var(--radius);
    cursor: pointer;
  }
  .action:hover,
  .action:focus-visible {
    background: color-mix(in srgb, currentColor 14%, transparent);
  }
  .toast.error {
    background: var(--error);
    color: var(--surface);
  }
</style>
