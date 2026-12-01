<script lang="ts">
  import { dialogs } from '../dialogs.svelte';
  import Dialog from './Dialog.svelte';

  let value = $state('');
  $effect(() => {
    if (dialogs.current?.kind === 'prompt') value = dialogs.current.initial;
  });
</script>

{#if dialogs.current?.kind === 'confirm'}
  {@const c = dialogs.current}
  <Dialog title={c.title} onclose={() => dialogs.close(false)} onsubmit={() => dialogs.close(true)}>
    {#if c.text}<p style="margin: 0">{c.text}</p>{/if}
    {#snippet actions()}
      <button type="button" class="btn" onclick={() => dialogs.close(false)}>Cancel</button>
      <!-- svelte-ignore a11y_autofocus -->
      <button type="submit" class="btn filled" class:danger={c.danger} autofocus>{c.confirm}</button>
    {/snippet}
  </Dialog>
{:else if dialogs.current?.kind === 'prompt'}
  {@const p = dialogs.current}
  <Dialog title={p.title} onclose={() => dialogs.close(undefined)} onsubmit={() => value.trim() && dialogs.close(value)}>
    <label class="field">
      {p.label}
      <!-- svelte-ignore a11y_autofocus -->
      <input bind:value autofocus maxlength={p.maxLength ?? 200} />
    </label>
    {#if p.help}<p class="help">{p.help}</p>{/if}
    {#snippet actions()}
      <button type="button" class="btn" onclick={() => dialogs.close(undefined)}>Cancel</button>
      <button type="submit" class="btn filled" disabled={!value.trim()}>{p.confirm}</button>
    {/snippet}
  </Dialog>
{/if}
