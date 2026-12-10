<script lang="ts">
  import type { ReceiptModel } from '../../lib/api/tasky-api';
  import { formatCost } from '../../lib/domain/receipts';

  /**
   * Picks an OpenRouter model for reading receipts: the recommended ones (with their cost per
   * receipt), or "Other model…" for a searchable list of the rest, which weren't tested.
   */
  let {
    models,
    value = $bindable(),
    label,
    none,
    onpick,
  }: {
    models: ReceiptModel[];
    /** The model ID; '' for none. */
    value: string;
    label: string;
    /** Offer "no model" with this text (for the fallback). */
    none?: string;
    onpick?: (id: string) => void;
  } = $props();

  const uid = $props.id();
  const OTHER = '\u0000other';
  const recommended = $derived(models.filter((m) => m.recommended));
  const others = $derived(models.filter((m) => !m.recommended));
  const current = $derived(models.find((m) => m.id === value));
  /** A model that isn't recommended (or isn't listed any more) gets an option of its own. */
  const custom = $derived(value !== '' && !recommended.some((m) => m.id === value));
  let searching = $state(false);
  let query = $state('');
  const matches = $derived.by(() => {
    const q = query.trim().toLowerCase();
    return others.filter((m) => !q || m.name.toLowerCase().includes(q) || m.id.toLowerCase().includes(q)).slice(0, 100);
  });

  function change(e: Event & { currentTarget: HTMLSelectElement }) {
    const v = e.currentTarget.value;
    if (v === OTHER) {
      e.currentTarget.value = value;
      searching = true;
      return;
    }
    set(v);
  }

  function set(id: string) {
    value = id;
    searching = false;
    query = '';
    onpick?.(id);
  }
</script>

<div class="field">
  <label for="{uid}-model">{label}</label>
  <select id="{uid}-model" {value} onchange={change}>
    {#if none !== undefined}<option value="">{none}</option>{/if}
    <optgroup label="Recommended">
      {#each recommended as m (m.id)}<option value={m.id}>{m.name} · {formatCost(m.cost_per_receipt_usd)}</option>{/each}
    </optgroup>
    {#if custom}
      <optgroup label="Not tested with receipts">
        <option {value}>{current ? `${current.name} · ${formatCost(current.cost_per_receipt_usd)}` : `${value} (not offered any more)`}</option>
      </optgroup>
    {/if}
    {#if others.length > 0}<option value={OTHER}>Other model…</option>{/if}
  </select>
  {#if custom && !searching}<p class="help warn">This model was not tested with receipts. Check its results carefully, or use the Test button.</p>{/if}
  {#if searching}
    <div class="other">
      <input
        type="search"
        bind:value={query}
        placeholder="Search {others.length} models"
        aria-label="Search models"
        onkeydown={(e) => {
          if (e.key === 'Enter') e.preventDefault(); // not the form's submit
          if (e.key === 'Escape') {
            e.preventDefault();
            searching = false;
          }
        }}
      />
      <p class="help warn">Not tested with receipts: these models may misread lines, and some cost much more.</p>
      <ul>
        {#each matches as m (m.id)}
          <li>
            <button type="button" class:selected={m.id === value} onclick={() => set(m.id)}>
              <span>{m.name}</span>
              <span class="muted small">{m.id} · {formatCost(m.cost_per_receipt_usd)}</span>
            </button>
          </li>
        {:else}
          <li class="muted small none">No model matches “{query}”.</li>
        {/each}
      </ul>
      <div><button type="button" class="btn" onclick={() => (searching = false)}>Cancel</button></div>
    </div>
  {/if}
</div>

<style>
  .other {
    display: grid;
    gap: 0.4rem;
    padding: 0.6rem;
    border-radius: var(--radius);
    background: var(--surface-2);
  }
  .warn {
    color: var(--error);
  }
  ul {
    list-style: none;
    margin: 0;
    padding: 0;
    max-height: 16rem;
    overflow: auto;
    border: 1px solid var(--border);
    border-radius: var(--radius-sm);
    background: var(--surface);
  }
  li + li {
    border-top: 1px solid var(--border);
  }
  li button {
    all: unset;
    box-sizing: border-box;
    width: 100%;
    display: grid;
    padding: 0.4rem 0.6rem;
    cursor: pointer;
    color: var(--text);
    font-weight: 400;
  }
  li button:hover,
  li button:focus-visible,
  li button.selected {
    background: var(--primary-soft);
  }
  .none {
    padding: 0.4rem 0.6rem;
  }
</style>
