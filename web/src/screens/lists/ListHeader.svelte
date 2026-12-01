<script lang="ts">
  import type { Snippet } from 'svelte';
  import Icon from '../../lib/components/Icon.svelte';

  /** Title row of a list with its actions: copy as text, rename, delete. */
  let {
    title,
    oncopy,
    onrename,
    ondelete,
    children,
  }: { title: string; oncopy: () => void; onrename: () => void; ondelete: () => void; children?: Snippet } = $props();
</script>

<div class="page-header">
  <h1>{title}</h1>
  {@render children?.()}
  <div class="row">
    <button class="icon-btn" type="button" onclick={oncopy} title="Copy as text"><Icon name="copy" label="Copy as text" /></button>
    <button class="icon-btn" type="button" onclick={onrename} title="Rename list"><Icon name="edit" label="Rename list" /></button>
    <button class="icon-btn danger" type="button" onclick={ondelete} title="Delete list"><Icon name="trash" label="Delete list" /></button>
  </div>
</div>
