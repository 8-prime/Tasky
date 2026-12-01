<script lang="ts">
  import { app } from '../app.svelte';
  import { dialogs } from '../dialogs.svelte';

  /** Category picker: "Automatic (…)" (undefined), any category, or a new one. */
  let {
    value = $bindable(),
    itemName,
    onchange: changed,
  }: { value?: string; itemName: string; onchange?: (id: string | undefined) => void } = $props();

  const NEW = '__new__';
  const automatic = $derived(app.db.categories.automatic(itemName));

  async function onchange(e: Event) {
    const select = e.currentTarget as HTMLSelectElement;
    if (select.value !== NEW) {
      value = select.value || undefined;
      changed?.(value);
      return;
    }
    select.value = value ?? '';
    const name = await dialogs.prompt({ title: 'New category', label: 'Name', maxLength: 64, confirm: 'Create' });
    if (name?.trim()) {
      value = app.repo.createCategory(name);
      changed?.(value);
    }
  }
</script>

<label class="field">
  Category
  <select value={value ?? ''} {onchange}>
    <option value="">{automatic ? `Automatic (${automatic.name})` : 'Automatic (none found)'}</option>
    {#each app.db.categories.all as c (c.id)}
      <option value={c.id}>{c.name}</option>
    {/each}
    <option value={NEW}>New category…</option>
  </select>
  <span class="help">Automatic picks a category from the name. Your choice is used for this item everywhere.</span>
</label>
