<script lang="ts">
  import { tick } from 'svelte';
  import { app } from '../../lib/app.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import { MAX_SECTION, newKey, parseIngredientLine, splitIngredients, type IngredientDraft, type ParsedIngredient } from '../../lib/domain/recipe';
  import { UNIT_CODES, number, parseAmount } from '../../lib/domain/units';
  import { normalizeName } from '../../lib/sync/opApplier';

  /**
   * The meal's ingredients as editable rows, plus a quick-add line that reads "200 g flour". Pasting
   * several lines (into the quick-add line or a name) adds one ingredient per line. Items are
   * matched by name when saving, like everywhere else; new ones are categorized automatically.
   */
  let { ingredients = $bindable(), sections, invalid }: { ingredients: IngredientDraft[]; sections: string[]; invalid: Set<string> } = $props();

  const id = $props.id();
  const db = $derived(app.db);
  let root = $state<HTMLElement>();
  let quick = $state('');
  let quickSection = $state('');
  let quickInput = $state<HTMLInputElement>();

  const toRow = (p: ParsedIngredient, section: string): IngredientDraft => ({
    key: newKey(),
    name: p.name,
    amount: p.amount == null ? '' : number(p.amount),
    unit: p.unit ?? '',
    note: p.note ?? '',
    section: p.section ?? section,
  });

  /** Where a new row's item would come from: the catalog, or a new item in its automatic category. */
  function hint(name: string): string | undefined {
    if (!name.trim()) return undefined;
    const item = db.itemsByName.get(normalizeName(name));
    if (item) return undefined;
    return `New item · ${db.categories.automatic(name)?.name ?? 'Other'}`;
  }

  function addQuick(e?: Event) {
    e?.preventDefault();
    const p = parseIngredientLine(quick);
    if (!p) return;
    ingredients = [...ingredients, toRow(p, quickSection.trim())];
    quick = '';
    quickInput?.focus();
  }

  function pasteLines(e: ClipboardEvent, replaceKey?: string) {
    const text = e.clipboardData?.getData('text/plain') ?? '';
    if (text.split(/\r?\n/).filter((l) => l.trim()).length < 2) return; // one line: a normal paste
    e.preventDefault();
    const rows = splitIngredients(text, quickSection).map((p) => toRow(p, ''));
    const at = replaceKey ? ingredients.findIndex((i) => i.key === replaceKey) : -1;
    if (at >= 0 && !ingredients[at].name.trim()) ingredients = [...ingredients.slice(0, at), ...rows, ...ingredients.slice(at + 1)];
    else ingredients = [...ingredients, ...rows];
    if (rows.length) app.toast(`Added ${rows.length} ${rows.length === 1 ? 'ingredient' : 'ingredients'}. Check the amounts and units.`);
  }

  async function remove(i: number) {
    const next = ingredients[i + 1] ?? ingredients[i - 1];
    ingredients = ingredients.filter((_, n) => n !== i);
    await tick();
    (next ? root?.querySelector<HTMLInputElement>(`input[data-key="${next.key}"]`) : quickInput)?.focus();
  }

  /** Enter in a row jumps to the quick-add line, ready for the next ingredient. */
  function rowKey(e: KeyboardEvent) {
    if (e.key === 'Enter') {
      e.preventDefault();
      quickInput?.focus();
    }
  }
</script>

<div bind:this={root}>
  {#if ingredients.length}
    <div class="table" role="group" aria-label="Ingredients">
      <div class="head" aria-hidden="true">
        <span>Ingredient</span>
        <span>Amount</span>
        <span>Unit</span>
        <span>Note</span>
        <span>Section</span>
        <span></span>
      </div>
      {#each ingredients as ing, i (ing.key)}
        {@const h = hint(ing.name)}
        <div class="line" class:bad={invalid.has(ing.key)}>
          <span class="name">
            <input
              data-key={ing.key}
              bind:value={ing.name}
              list="{id}-items"
              autocomplete="off"
              maxlength="200"
              aria-label="Ingredient {i + 1}"
              aria-invalid={invalid.has(ing.key) && !ing.name.trim()}
              onkeydown={rowKey}
              onpaste={(e) => pasteLines(e, ing.key)}
            />
            {#if h}<span class="hint">{h}</span>{/if}
          </span>
          <input
           
            bind:value={ing.amount}
            inputmode="decimal"
            aria-label="Amount of ingredient {i + 1}"
            aria-invalid={ing.amount.trim() !== '' && parseAmount(ing.amount) === undefined}
            onkeydown={rowKey}
          />
          <input bind:value={ing.unit} list="{id}-units" autocomplete="off" maxlength="32" aria-label="Unit of ingredient {i + 1}" onkeydown={rowKey} />
          <input bind:value={ing.note} maxlength="1000" aria-label="Note for ingredient {i + 1}" onkeydown={rowKey} />
          <input
           
            bind:value={ing.section}
            list="{id}-sections"
            autocomplete="off"
            maxlength={MAX_SECTION}
            aria-label="Section of ingredient {i + 1}"
            placeholder="—"
            onkeydown={rowKey}
          />
          <button class="icon-btn danger" type="button" onclick={() => remove(i)} title="Remove ingredient"><Icon name="trash" size={16} label="Remove ingredient {i + 1}" /></button>
        </div>
      {/each}
    </div>
  {:else}
    <p class="muted small">No ingredients yet.</p>
  {/if}

  <div class="quick card">
    <label class="field grow">
      Add ingredient
      <input
        bind:this={quickInput}
        bind:value={quick}
        list="{id}-items"
        autocomplete="off"
        maxlength="400"
        placeholder="e.g. 200 g flour, sifted — or paste a whole ingredient list"
        onkeydown={(e) => {
          if (e.key === 'Enter') addQuick(e);
        }}
        onpaste={(e) => pasteLines(e)}
      />
    </label>
    <label class="field sec">
      Section
      <input bind:value={quickSection} list="{id}-sections" maxlength={MAX_SECTION} placeholder="none" onkeydown={(e) => e.key === 'Enter' && addQuick(e)} />
    </label>
    <button class="btn filled" type="button" onclick={addQuick} disabled={!quick.trim()}><Icon name="plus" size={18} /> Add</button>
  </div>
  <p class="help">
    <kbd>Enter</kbd> adds the line and stays here for the next one. Amount and unit are read from the start (“1 1/2 tbsp”, “500g”), text after a comma or in brackets
    becomes the note, and “Dough:” lines in a pasted list start a section.
  </p>

  <datalist id="{id}-items">
    {#each db.itemList as item (item.id)}<option value={item.name}></option>{/each}
  </datalist>
  <datalist id="{id}-units">
    {#each UNIT_CODES as u (u)}<option value={u}></option>{/each}
  </datalist>
  <datalist id="{id}-sections">
    {#each sections as v (v)}<option value={v}></option>{/each}
  </datalist>
</div>

<style>
  .table {
    display: grid;
    gap: 0.3rem;
  }
  .head,
  .line {
    display: grid;
    grid-template-columns: minmax(10rem, 2.2fr) 5rem 5.5rem minmax(6rem, 1.5fr) minmax(6rem, 1.2fr) 2.2rem;
    gap: 0.4rem;
    align-items: start;
  }
  .head {
    font-size: 0.75rem;
    font-weight: 650;
    text-transform: uppercase;
    letter-spacing: 0.05em;
    color: var(--muted);
    padding: 0 0.1rem;
  }
  .line.bad .name input {
    border-color: var(--error);
  }
  .name {
    display: grid;
    gap: 0.1rem;
  }
  .hint {
    font-size: 0.72rem;
    color: var(--muted);
    padding-left: 0.15rem;
  }
  .quick {
    display: flex;
    gap: 0.6rem;
    align-items: end;
    padding: 0.75rem;
    margin: 0.9rem 0 0.4rem;
    background: var(--surface-2);
  }
  .sec {
    width: 10rem;
  }
  @media (max-width: 900px) {
    .head {
      display: none;
    }
    .line {
      grid-template-columns: 1fr 1fr 2.2rem;
      padding-bottom: 0.5rem;
      border-bottom: 1px solid var(--border);
    }
    .name {
      grid-column: 1 / -1;
    }
    .quick {
      flex-wrap: wrap;
    }
  }
</style>
