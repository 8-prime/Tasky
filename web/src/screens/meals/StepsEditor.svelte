<script lang="ts">
  import { tick } from 'svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import { MAX_SECTION, move, newKey, splitSteps, type StepDraft } from '../../lib/domain/recipe';
  import { autosize } from './autosize';

  /**
   * The recipe's steps. Enter adds the next step, Shift+Enter a line break, Alt+↑/↓ moves a step,
   * Backspace in an empty step removes it. Pasting several lines adds one step per line. Steps
   * can be dragged by their handle.
   */
  let { steps = $bindable(), sections }: { steps: StepDraft[]; sections: string[] } = $props();

  const id = $props.id();
  let root = $state<HTMLElement>();

  async function focus(key: string, at: 'start' | 'end' = 'end') {
    await tick();
    const el = root?.querySelector<HTMLTextAreaElement>(`textarea[data-key="${key}"]`);
    if (!el) return;
    el.focus();
    const pos = at === 'end' ? el.value.length : 0;
    el.setSelectionRange(pos, pos);
  }

  function insertAfter(i: number, list: StepDraft[]) {
    steps = [...steps.slice(0, i + 1), ...list, ...steps.slice(i + 1)];
  }

  function add(after = steps.length - 1) {
    const s = { key: newKey(), text: '', section: steps[after]?.section ?? '' };
    insertAfter(after, [s]);
    void focus(s.key);
  }

  function remove(i: number) {
    const prev = steps[i - 1] ?? steps[i + 1];
    // Keep one row to type into.
    steps = steps.length === 1 ? [{ key: newKey(), text: '', section: '' }] : steps.filter((_, n) => n !== i);
    if (prev) void focus(prev.key);
  }

  function shift(i: number, by: number) {
    const key = steps[i].key;
    steps = move(steps, i, i + by);
    void focus(key);
  }

  function onkeydown(e: KeyboardEvent, i: number) {
    const s = steps[i];
    if (e.key === 'Enter' && !e.shiftKey && !e.ctrlKey && !e.metaKey && !e.altKey) {
      e.preventDefault();
      if (s.text.trim()) add(i);
    } else if (e.altKey && (e.key === 'ArrowUp' || e.key === 'ArrowDown')) {
      e.preventDefault();
      shift(i, e.key === 'ArrowUp' ? -1 : 1);
    } else if (e.key === 'Backspace' && s.text === '' && steps.length > 1) {
      e.preventDefault();
      remove(i);
    }
  }

  function onpaste(e: ClipboardEvent, i: number) {
    const text = e.clipboardData?.getData('text/plain') ?? '';
    const pasted = splitSteps(text, steps[i].section);
    if (text.split(/\r?\n/).filter((l) => l.trim()).length < 2) return; // one line: a normal paste
    e.preventDefault();
    const rows = pasted.map((p) => ({ key: newKey(), text: p.text, section: p.section ?? '' }));
    if (rows.length === 0) return;
    if (steps[i].text.trim() === '') steps = [...steps.slice(0, i), ...rows, ...steps.slice(i + 1)];
    else insertAfter(i, rows);
    void focus(rows[rows.length - 1].key);
  }

  // ----- drag and drop (by the handle only, so text stays selectable) -----
  let armed = $state<number | undefined>(undefined);
  let from = $state<number | undefined>(undefined);
  let over = $state<number | undefined>(undefined);

  function ondrop(e: DragEvent, i: number) {
    e.preventDefault();
    if (from !== undefined) steps = move(steps, from, i);
    from = over = armed = undefined;
  }
</script>

<div bind:this={root}>
  <ol class="steps">
    {#each steps as s, i (s.key)}
      {@const heading = s.section.trim() && s.section.trim() !== steps[i - 1]?.section.trim()}
      <li
        class:dragging={from === i}
        class:over-before={over === i && from !== undefined && from > i}
        class:over-after={over === i && from !== undefined && from < i}
        draggable={armed === i}
        ondragstart={(e) => {
          from = i;
          e.dataTransfer?.setData('text/plain', s.text);
          if (e.dataTransfer) e.dataTransfer.effectAllowed = 'move';
        }}
        ondragover={(e) => {
          if (from === undefined) return;
          e.preventDefault();
          over = i;
        }}
        ondrop={(e) => ondrop(e, i)}
        ondragend={() => (from = over = armed = undefined)}
      >
        {#if heading}<h3 class="sec">{s.section.trim()}</h3>{/if}
        <div class="row-inner">
          <span
            class="handle"
            title="Drag to reorder (or Alt+↑/↓)"
            role="presentation"
            onpointerdown={() => (armed = i)}
            onpointerup={() => (armed = undefined)}
          >
            <Icon name="grip" size={18} />
          </span>
          <span class="num" aria-hidden="true">{i + 1}</span>
          <textarea
            data-key={s.key}
            bind:value={s.text}
            use:autosize={s.text}
            rows="1"
            maxlength="5000"
            aria-label="Step {i + 1}"
            placeholder={i === 0 ? 'Describe the first step, or paste the whole method' : 'Next step'}
            onkeydown={(e) => onkeydown(e, i)}
            onpaste={(e) => onpaste(e, i)}
          ></textarea>
          <input
            class="section"
            bind:value={s.section}
            list="{id}-sections"
            maxlength={MAX_SECTION}
            placeholder="Section"
            aria-label="Section of step {i + 1}"
            title="Heading this step belongs to, e.g. “For the sauce”"
          />
          <span class="tools">
            <button class="icon-btn" type="button" onclick={() => shift(i, -1)} disabled={i === 0} title="Move up (Alt+↑)"><Icon name="up" size={16} label="Move step {i + 1} up" /></button>
            <button class="icon-btn" type="button" onclick={() => shift(i, 1)} disabled={i === steps.length - 1} title="Move down (Alt+↓)"><Icon name="down" size={16} label="Move step {i + 1} down" /></button>
            <button class="icon-btn danger" type="button" onclick={() => remove(i)} disabled={steps.length === 1 && !s.text} title="Delete step"><Icon name="trash" size={16} label="Delete step {i + 1}" /></button>
          </span>
        </div>
      </li>
    {/each}
  </ol>
  <datalist id="{id}-sections">
    {#each sections as v (v)}<option value={v}></option>{/each}
  </datalist>
  <div class="row foot">
    <button class="btn outlined" type="button" onclick={() => add()}><Icon name="plus" size={18} /> Add step</button>
    <span class="help">
      <kbd>Enter</kbd> next step · <kbd>Shift</kbd>+<kbd>Enter</kbd> line break · <kbd>Alt</kbd>+<kbd>↑</kbd>/<kbd>↓</kbd> move ·
      paste several lines to add several steps (“1.”/“Step 1:” is removed, “Heading:” lines become sections)
    </span>
  </div>
</div>

<style>
  .steps {
    list-style: none;
    margin: 0;
    padding: 0;
    display: grid;
    gap: 0.4rem;
  }
  li {
    border-radius: var(--radius-sm);
    border: 1px solid transparent;
  }
  li.dragging {
    opacity: 0.45;
  }
  li.over-before {
    border-top: 2px solid var(--primary);
  }
  li.over-after {
    border-bottom: 2px solid var(--primary);
  }
  .sec {
    margin: 0.75rem 0 0.25rem 3.6rem;
  }
  .row-inner {
    display: grid;
    grid-template-columns: 1.4rem 1.6rem minmax(0, 1fr) 10rem auto;
    gap: 0.4rem;
    align-items: start;
  }
  .handle {
    display: grid;
    place-items: center;
    height: 2.3rem;
    color: var(--muted);
    cursor: grab;
    border-radius: var(--radius-sm);
  }
  .handle:hover {
    background: var(--surface-2);
    color: var(--text);
  }
  .num {
    font-weight: 700;
    color: var(--primary);
    text-align: right;
    padding-top: 0.45rem;
    font-variant-numeric: tabular-nums;
  }
  textarea {
    resize: none;
    overflow: hidden;
    line-height: 1.45;
    min-height: 2.3rem;
  }
  .section {
    font-size: 0.85rem !important;
    height: 2.3rem;
  }
  .tools {
    display: flex;
  }
  .tools .icon-btn {
    width: 1.9rem;
    height: 2.3rem;
  }
  .tools .icon-btn:disabled {
    opacity: 0.3;
    cursor: default;
    background: none;
  }
  .foot {
    margin-top: 0.75rem;
    flex-wrap: wrap;
  }
  @media (max-width: 760px) {
    .row-inner {
      grid-template-columns: 1.4rem 1.6rem minmax(0, 1fr);
    }
    .section,
    .tools {
      grid-column: 3;
    }
  }
</style>
