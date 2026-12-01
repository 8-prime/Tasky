<script lang="ts">
  import { ListKind } from '../../lib/api/tasky-api';
  import Dialog from '../../lib/components/Dialog.svelte';

  let { onclose, oncreate }: { onclose: () => void; oncreate: (name: string, kind: ListKind) => void } = $props();
  let name = $state('');
  let kind = $state<ListKind>(ListKind.Grocery);
  const kinds = [
    { kind: ListKind.Grocery, label: 'Grocery list', help: 'Items with amounts. Meals from the planner add up here.' },
    { kind: ListKind.Checklist, label: 'Checklist', help: 'Simple to-dos you tick off.' },
    { kind: ListKind.Note, label: 'Note', help: 'Free text, shared with everyone.' },
  ];
</script>

<Dialog title="New list" {onclose} onsubmit={() => name.trim() && oncreate(name, kind)}>
  <label class="field">
    Name
    <!-- svelte-ignore a11y_autofocus -->
    <input bind:value={name} maxlength="200" autofocus />
  </label>
  <fieldset>
    <legend>Type</legend>
    {#each kinds as k (k.kind)}
      <label class="kind">
        <input type="radio" name="kind" value={k.kind} bind:group={kind} />
        <span><strong>{k.label}</strong><br /><span class="help">{k.help}</span></span>
      </label>
    {/each}
  </fieldset>
  {#snippet actions()}
    <button type="button" class="btn" onclick={onclose}>Cancel</button>
    <button type="submit" class="btn filled" disabled={!name.trim()}>Create</button>
  {/snippet}
</Dialog>

<style>
  fieldset {
    border: 0;
    padding: 0;
    margin: 0;
    display: grid;
    gap: 0.5rem;
  }
  legend {
    font-size: 0.85rem;
    color: var(--muted);
    font-weight: 550;
    margin-bottom: 0.25rem;
  }
  .kind {
    display: flex;
    gap: 0.75rem;
    align-items: flex-start;
    padding: 0.6rem 0.75rem;
    border: 1px solid var(--border);
    border-radius: var(--radius-sm);
    cursor: pointer;
  }
  .kind:has(input:checked) {
    border-color: var(--primary);
    background: var(--primary-soft);
  }
  .kind input {
    margin-top: 0.2rem;
  }
</style>
