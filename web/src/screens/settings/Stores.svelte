<script lang="ts">
  import { app } from '../../lib/app.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import { dialogs } from '../../lib/dialogs.svelte';

  const db = $derived(app.db);
  let openStore = $state<string | undefined>(undefined);
  const store = $derived(db.stores.find((s) => s.id === openStore));
  const layout = $derived(store ? db.categories.ordered(store) : []);

  async function newStore() {
    const name = await dialogs.prompt({ title: 'New store', label: 'Name', confirm: 'Create' });
    if (name?.trim()) openStore = app.repo.createStore(name);
  }

  async function renameStore(id: string, current: string) {
    const name = await dialogs.prompt({ title: 'Rename store', label: 'Name', initial: current });
    if (name?.trim()) app.repo.renameStore(id, name);
  }

  async function deleteStore(id: string, name: string) {
    if (!(await dialogs.confirm({ title: `Delete “${name}”?`, text: 'Its layout is removed for everyone in the household.' }))) return;
    app.repo.deleteStore(id);
    if (app.selectedStoreId === id) app.selectStore(undefined);
    if (openStore === id) openStore = undefined;
  }

  async function newCategory() {
    const name = await dialogs.prompt({ title: 'New category', label: 'Name', confirm: 'Create', maxLength: 64 });
    if (name?.trim()) app.repo.createCategory(name);
  }

  async function renameCategory(id: string, current: string) {
    const name = await dialogs.prompt({ title: 'Rename category', label: 'Name', initial: current, maxLength: 64 });
    if (name?.trim()) app.repo.renameCategory(id, name);
  }

  async function deleteCategory(id: string, name: string) {
    const ok = await dialogs.confirm({
      title: `Delete “${name}”?`,
      text: 'Items put in it by hand go back to automatic. This applies to everyone in the household.',
    });
    if (ok) app.repo.deleteCategory(id);
  }
</script>

<section id="stores" class="card">
  <div class="row">
    <h2 class="grow">Stores</h2>
    <button class="btn" type="button" onclick={newStore}><Icon name="plus" size={18} /> New store</button>
  </div>
  <p class="help">A store’s layout sorts the list in the order you walk through it. Each browser and phone picks its own store on the list.</p>
  {#if db.stores.length === 0}
    <p class="muted">No stores yet. Without one, the list uses the default order.</p>
  {:else}
    <ul class="stores">
      {#each db.stores as s (s.id)}
        <li>
          <button class="btn store-name grow" class:open={openStore === s.id} type="button" onclick={() => (openStore = openStore === s.id ? undefined : s.id)} aria-expanded={openStore === s.id}>
            <Icon name="store" size={18} />
            <span class="grow">{s.name}</span>
            <span class="muted small">{s.category_order.length ? 'Custom layout' : 'Default order'}</span>
          </button>
          <button class="icon-btn" type="button" onclick={() => renameStore(s.id, s.name)} title="Rename store"><Icon name="edit" size={18} label="Rename store" /></button>
          <button class="icon-btn danger" type="button" onclick={() => deleteStore(s.id, s.name)} title="Delete store"><Icon name="trash" size={18} label="Delete store" /></button>
        </li>
      {/each}
    </ul>
  {/if}
  {#if store}
    <div class="layout">
      <div class="row">
        <h3 class="grow">Layout of {store.name}</h3>
        <button class="btn" type="button" onclick={() => app.repo.setStoreOrder(store.id, [])} disabled={store.category_order.length === 0}>Reset to default order</button>
      </div>
      <p class="help">Put the categories in the order you pass them in this store. The list follows this order when the store is chosen.</p>
      <ol>
        {#each layout as c, i (c.id)}
          <li>
            <span class="pos muted">{i + 1}</span>
            <span class="grow">{c.name}</span>
            <button class="icon-btn" type="button" disabled={i === 0} onclick={() => app.repo.moveStoreCategory(store.id, c.id, -1)} title="Move {c.name} up"><Icon name="up" size={18} label="Move {c.name} up" /></button>
            <button class="icon-btn" type="button" disabled={i === layout.length - 1} onclick={() => app.repo.moveStoreCategory(store.id, c.id, 1)} title="Move {c.name} down"><Icon name="down" size={18} label="Move {c.name} down" /></button>
          </li>
        {/each}
      </ol>
    </div>
  {/if}
</section>

<section id="categories" class="card">
  <div class="row">
    <h2 class="grow">Categories</h2>
    <button class="btn" type="button" onclick={newCategory}><Icon name="plus" size={18} /> New category</button>
  </div>
  <p class="help">Items are sorted into these automatically by name. Use an item’s details on the list to choose a different one.</p>
  <ul class="categories">
    {#each db.categories.all as c (c.id)}
      <li>
        <Icon name="tag" size={16} />
        <span class="grow">{c.name}</span>
        <button class="icon-btn" type="button" onclick={() => renameCategory(c.id, c.name)} title="Rename category"><Icon name="edit" size={18} label="Rename {c.name}" /></button>
        <button class="icon-btn danger" type="button" onclick={() => deleteCategory(c.id, c.name)} title="Delete category"><Icon name="trash" size={18} label="Delete {c.name}" /></button>
      </li>
    {/each}
  </ul>
</section>

<style>
  ul,
  ol {
    list-style: none;
    margin: 0;
    padding: 0;
  }
  li {
    display: flex;
    align-items: center;
    gap: 0.4rem;
  }
  .stores {
    display: grid;
    gap: 0.25rem;
  }
  .store-name {
    justify-content: flex-start;
    text-align: left;
    border-radius: var(--radius-sm);
    color: var(--text);
  }
  .store-name.open {
    background: var(--primary-soft);
  }
  .layout {
    border: 1px solid var(--border);
    border-radius: var(--radius);
    padding: 0.75rem 1rem;
    display: grid;
    gap: 0.5rem;
  }
  .layout li {
    padding: 0.05rem 0;
  }
  .pos {
    width: 1.6rem;
    text-align: right;
    font-variant-numeric: tabular-nums;
  }
  .categories {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(16rem, 1fr));
    gap: 0 1.5rem;
  }
  .categories li {
    color: var(--text);
  }
</style>
