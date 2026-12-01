<script lang="ts">
  import { app } from '../app.svelte';
  import type { ItemRow } from '../domain/rows';
  import { normalizeName } from '../sync/opApplier';

  /** An item name with suggestions from the household catalog. */
  let {
    value = $bindable(''),
    onpick,
    label = 'Item',
    autofocus = false,
    inputEl = $bindable(),
  }: {
    value?: string;
    onpick?: (item: ItemRow) => void;
    label?: string;
    autofocus?: boolean;
    inputEl?: HTMLInputElement;
  } = $props();

  const id = $props.id();
</script>

<label class="field">
  {label}
  <!-- svelte-ignore a11y_autofocus -->
  <input
    bind:this={inputEl}
    bind:value
    list="{id}-items"
    autocomplete="off"
    maxlength="200"
    {autofocus}
    oninput={() => {
      const hit = app.db.itemsByName.get(normalizeName(value));
      if (hit && hit.name === value) onpick?.(hit);
    }}
  />
</label>
<datalist id="{id}-items">
  {#each app.db.itemList as item (item.id)}
    <option value={item.name}></option>
  {/each}
</datalist>
