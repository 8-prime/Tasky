<script lang="ts">
  import { ListKind } from '../lib/api/tasky-api';
  import { app } from '../lib/app.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import { listKind } from '../lib/data';
  import { dialogs } from '../lib/dialogs.svelte';
  import { link, router } from '../lib/router.svelte';
  import Checklist from './lists/Checklist.svelte';
  import Grocery from './lists/Grocery.svelte';
  import NewListDialog from './lists/NewListDialog.svelte';
  import Note from './lists/Note.svelte';

  const lists = $derived(app.db.lists);
  const selectedId = $derived(router.segments[1]);
  const list = $derived(lists.find((l) => l.id === selectedId) ?? lists[0]);
  let creating = $state(false);

  // /lists (or a list that was deleted) shows the first list.
  $effect(() => {
    if (list && list.id !== selectedId) router.navigate(`/lists/${list.id}`, { replace: true });
  });

  const icons: Record<string, string> = { grocery: 'cart', checklist: 'checklist', note: 'note' };

  async function rename() {
    if (!list) return;
    const name = await dialogs.prompt({ title: 'Rename list', label: 'Name', initial: list.name });
    if (name?.trim()) app.repo.renameList(list.id, name);
  }

  async function remove() {
    if (!list) return;
    const ok = await dialogs.confirm({
      title: `Delete “${list.name}”?`,
      text: 'The list and everything on it are removed for everyone in the household.',
    });
    if (ok) {
      app.repo.deleteList(list.id);
      router.navigate('/lists', { replace: true });
    }
  }
</script>

<div class="layout">
  <aside class="lists" aria-label="Lists">
    <div class="row head">
      <h2 class="grow">Lists</h2>
      <button class="icon-btn" type="button" onclick={() => (creating = true)} title="New list"><Icon name="plus" label="New list" /></button>
    </div>
    <ul>
      {#each lists as l (l.id)}
        <li>
          <a href="/lists/{l.id}" onclick={link} aria-current={l.id === list?.id ? 'page' : undefined}>
            <Icon name={icons[listKind(l)]} size={18} />
            <span class="grow name">{l.name}</span>
          </a>
        </li>
      {/each}
    </ul>
    <button class="btn outlined new" type="button" onclick={() => (creating = true)}><Icon name="plus" size={18} /> New list</button>
  </aside>

  <section class="content">
    {#if !list}
      <p class="empty">No lists yet. Create one to get started.</p>
    {:else}
      {#key list.id}
        {#if listKind(list) === ListKind.Checklist}
          <Checklist {list} onrename={rename} ondelete={remove} />
        {:else if listKind(list) === ListKind.Note}
          <Note {list} onrename={rename} ondelete={remove} />
        {:else}
          <Grocery {list} onrename={rename} ondelete={remove} />
        {/if}
      {/key}
    {/if}
  </section>
</div>

{#if creating}
  <NewListDialog
    onclose={() => (creating = false)}
    oncreate={(name, kind) => {
      creating = false;
      router.navigate(`/lists/${app.repo.createList(name, kind)}`);
    }}
  />
{/if}

<style>
  .layout {
    display: grid;
    grid-template-columns: 15rem minmax(0, 1fr);
    min-height: 100vh;
  }
  .lists {
    border-right: 1px solid var(--border);
    padding: 1.25rem 0.75rem;
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
  }
  .head {
    padding: 0 0.25rem 0 0.6rem;
  }
  ul {
    list-style: none;
    padding: 0;
    margin: 0;
    display: grid;
    gap: 0.1rem;
  }
  ul a {
    display: flex;
    align-items: center;
    gap: 0.6rem;
    padding: 0.45rem 0.7rem;
    border-radius: var(--radius-sm);
    color: var(--text);
    text-decoration: none;
  }
  ul a:hover {
    background: var(--surface-2);
  }
  ul a[aria-current='page'] {
    background: var(--primary-soft);
    font-weight: 600;
  }
  .name {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .new {
    align-self: flex-start;
    margin-top: 0.5rem;
  }
  .content {
    min-width: 0;
  }
  @media (max-width: 900px) {
    .layout {
      grid-template-columns: 1fr;
      min-height: 0;
    }
    .lists {
      border-right: 0;
      border-bottom: 1px solid var(--border);
      flex-direction: row;
      align-items: center;
      overflow-x: auto;
      padding: 0.5rem 0.75rem;
    }
    .head {
      display: none;
    }
    ul {
      display: flex;
    }
    ul a {
      white-space: nowrap;
    }
    .new {
      margin: 0;
    }
  }
</style>
