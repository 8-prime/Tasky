<script lang="ts">
  import { app } from '../../lib/app.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import type { ListEntryRow, ListRow } from '../../lib/domain/rows';
  import { checklistText } from '../../lib/domain/shareText';
  import { copyText } from '../../lib/clipboard';
  import { clearedText } from '../../lib/toasts.svelte';
  import ListHeader from './ListHeader.svelte';

  let { list, onrename, ondelete }: { list: ListRow; onrename: () => void; ondelete: () => void } = $props();

  const all = $derived(app.db.listEntries.filter((e) => e.list_id === list.id));
  // Unchecked first in creation order (UUIDv7 ids sort by time), then checked.
  const entries = $derived([...all.filter((e) => !e.checked), ...all.filter((e) => e.checked)]);
  const checkedCount = $derived(all.filter((e) => e.checked).length);

  let draft = $state('');
  let editing = $state<string | undefined>(undefined);
  let editText = $state('');

  function add(e: SubmitEvent) {
    e.preventDefault();
    if (!draft.trim()) return;
    app.repo.addEntry(list.id, draft);
    draft = '';
  }

  function clearChecked() {
    const undo = app.repo.clearCheckedEntries(list.id);
    app.offerUndo(clearedText(undo?.count ?? 0), undo);
  }

  function startEdit(entry: ListEntryRow) {
    editing = entry.id;
    editText = entry.text;
  }

  function finishEdit(entry: ListEntryRow) {
    if (editing !== entry.id) return;
    if (editText.trim() && editText.trim() !== entry.text) app.repo.setEntryText(entry.id, editText);
    editing = undefined;
  }

  function focusOnMount(node: HTMLInputElement) {
    node.focus();
    node.select();
  }
</script>

<div class="page narrow">
  <ListHeader title={list.name} oncopy={() => copyText(checklistText(list.name, entries))} {onrename} {ondelete} />

  <form class="add row" onsubmit={add}>
    <!-- svelte-ignore a11y_autofocus -->
    <input bind:value={draft} placeholder="Add an entry" aria-label="Add an entry" maxlength="1000" autofocus />
    <button class="btn filled" type="submit" disabled={!draft.trim()}><Icon name="plus" size={18} /> Add</button>
  </form>

  {#if entries.length === 0}
    <p class="empty">Nothing here yet. Type above to add the first entry.</p>
  {:else}
    <ul class="card">
      {#each entries as entry (entry.id)}
        <li class:checked={entry.checked}>
          <input type="checkbox" checked={entry.checked} onchange={() => app.repo.setEntryChecked(entry.id, !entry.checked)} aria-label={entry.text} />
          {#if editing === entry.id}
            <input
              class="grow"
              bind:value={editText}
              use:focusOnMount
              maxlength="1000"
              aria-label="Entry"
              onblur={() => finishEdit(entry)}
              onkeydown={(e) => {
                if (e.key === 'Enter') finishEdit(entry);
                if (e.key === 'Escape') editing = undefined;
              }}
            />
          {:else}
            <button class="text grow" type="button" ondblclick={() => startEdit(entry)} onclick={() => app.repo.setEntryChecked(entry.id, !entry.checked)}>
              <span>{entry.text}</span>
              {#if entry.checked && entry.checked_by}<span class="muted small">✓ {app.name(entry.checked_by)}</span>{/if}
            </button>
            <button class="icon-btn" type="button" onclick={() => startEdit(entry)} title="Edit entry"><Icon name="edit" size={18} label="Edit entry" /></button>
          {/if}
          <button class="icon-btn danger" type="button" onclick={() => app.offerUndo(`Deleted “${entry.text}”`, app.repo.deleteEntry(entry.id))} title="Delete"><Icon name="trash" size={18} label="Delete" /></button>
        </li>
      {/each}
    </ul>
    {#if checkedCount > 0}
      <div class="row footer">
        <span class="muted small grow">Checked ({checkedCount})</span>
        <button class="btn" type="button" onclick={clearChecked}>Clear checked</button>
      </div>
    {/if}
  {/if}
</div>

<style>
  .narrow {
    max-width: 48rem;
  }
  .add {
    margin-bottom: 1rem;
  }
  ul {
    list-style: none;
    margin: 0;
    padding: 0.25rem 0;
  }
  li {
    display: flex;
    align-items: center;
    gap: 0.5rem;
    padding: 0.15rem 0.5rem 0.15rem 1rem;
  }
  li + li {
    border-top: 1px solid var(--border);
  }
  .text {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    text-align: left;
    background: none;
    border: 0;
    padding: 0.55rem 0;
    cursor: pointer;
    overflow-wrap: anywhere;
  }
  li.checked .text > span:first-child {
    text-decoration: line-through;
    color: var(--muted);
  }
  .footer {
    margin-top: 0.75rem;
  }
</style>
