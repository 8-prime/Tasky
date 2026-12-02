<script lang="ts">
  import Icon from './Icon.svelte';

  /**
   * A list of short labels edited as chips: type and press Enter (or a comma) to add, Backspace in
   * the empty input removes the last one. [suggestions] are offered in the input and, when
   * [quick] is set, as one-click chips below it.
   */
  let {
    values = $bindable([]),
    label,
    suggestions = [],
    quick = false,
    placeholder = 'Type and press Enter',
    maxLength = 64,
  }: {
    values?: string[];
    label: string;
    suggestions?: string[];
    quick?: boolean;
    placeholder?: string;
    maxLength?: number;
  } = $props();

  const id = $props.id();
  let text = $state('');
  const has = (v: string) => values.some((x) => x.toLowerCase() === v.trim().toLowerCase());
  const open = $derived(suggestions.filter((s) => !has(s)));

  function add(v: string) {
    const t = v.trim().slice(0, maxLength);
    if (t && !has(t)) values = [...values, t];
  }

  function remove(i: number) {
    values = values.filter((_, n) => n !== i);
  }

  function onkeydown(e: KeyboardEvent) {
    if ((e.key === 'Enter' || e.key === ',') && text.trim()) {
      e.preventDefault();
      add(text);
      text = '';
    } else if (e.key === 'Enter') {
      e.preventDefault(); // don't submit the form from an empty chip input
    } else if (e.key === 'Backspace' && text === '' && values.length) {
      remove(values.length - 1);
    }
  }
</script>

<div class="field">
  <label for="{id}-input">{label}</label>
  <div class="box">
    {#each values as v, i (v)}
      <span class="chip value">
        {v}
        <button type="button" class="x" onclick={() => remove(i)} title="Remove {v}"><Icon name="close" size={12} label="Remove {v}" /></button>
      </span>
    {/each}
    <input
      id="{id}-input"
      bind:value={text}
      {onkeydown}
      onblur={() => {
        if (text.trim()) add(text);
        text = '';
      }}
      list={suggestions.length ? `${id}-list` : undefined}
      autocomplete="off"
      maxlength={maxLength}
      placeholder={values.length ? '' : placeholder}
    />
  </div>
  {#if suggestions.length}
    <datalist id="{id}-list">
      {#each open as s (s)}<option value={s}></option>{/each}
    </datalist>
  {/if}
  {#if quick && open.length}
    <div class="quick">
      {#each open as s (s)}
        <button type="button" class="chip suggestion" onclick={() => add(s)}>+ {s}</button>
      {/each}
    </div>
  {/if}
</div>

<style>
  label {
    font-size: 0.85rem;
    color: var(--muted);
    font-weight: 550;
  }
  .box {
    display: flex;
    flex-wrap: wrap;
    gap: 0.3rem;
    align-items: center;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-sm);
    padding: 0.25rem 0.35rem;
    min-height: 2.35rem;
  }
  .box:focus-within {
    outline: 2px solid var(--focus);
    outline-offset: -1px;
    border-color: transparent;
  }
  .box input {
    flex: 1;
    min-width: 7rem;
    border: 0 !important;
    outline: none !important;
    padding: 0.2rem 0.25rem !important;
    background: transparent !important;
  }
  .value {
    background: var(--primary-soft);
    color: var(--text);
    font-size: 0.85rem;
    padding: 0.1rem 0.2rem 0.1rem 0.55rem;
  }
  .x {
    display: inline-grid;
    place-items: center;
    border: 0;
    background: transparent;
    color: var(--muted);
    border-radius: 999px;
    width: 1.2rem;
    height: 1.2rem;
    cursor: pointer;
    padding: 0;
  }
  .x:hover {
    background: var(--surface-3);
    color: var(--text);
  }
  .quick {
    display: flex;
    flex-wrap: wrap;
    gap: 0.3rem;
    margin-top: 0.15rem;
  }
  .suggestion {
    border: 1px dashed var(--border);
    background: transparent;
    cursor: pointer;
    font-weight: 550;
  }
  .suggestion:hover {
    border-color: var(--primary);
    color: var(--primary);
  }
</style>
