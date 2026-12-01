<script lang="ts">
  import { app } from '../app.svelte';
  import Icon from './Icon.svelte';
</script>

<div class="toasts" role="status" aria-live="polite">
  {#each app.toasts as t (t.id)}
    <div class="toast" class:error={t.kind === 'error'}>
      <span class="grow">{t.text}</span>
      <button class="icon-btn" type="button" onclick={() => app.dismiss(t.id)}><Icon name="close" size={16} label="Dismiss" /></button>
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
  .toast.error {
    background: var(--error);
    color: var(--surface);
  }
</style>
