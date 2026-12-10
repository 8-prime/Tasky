<script lang="ts">
  import { tick } from 'svelte';
  import Icon from '../../lib/components/Icon.svelte';

  /**
   * The scanned receipt next to its lines, to compare them one by one (a common misreading
   * shifts every price by a line and still adds up). Zoom with the buttons, or click the photo
   * to zoom in at that spot and again to fit it.
   */
  let { src }: { src: string } = $props();

  const STEPS = [1, 1.5, 2, 3, 4];
  let step = $state(0);
  let view = $state<HTMLElement>();
  const zoom = $derived(STEPS[step]);

  /** Zooms to [next], keeping the point at ([x], [y]) of the view (default: its middle) in place. */
  async function zoomTo(next: number, x?: number, y?: number) {
    if (!view || next === step) return;
    const px = x ?? view.clientWidth / 2;
    const py = y ?? view.clientHeight / 2;
    const fx = (view.scrollLeft + px) / view.scrollWidth;
    const fy = (view.scrollTop + py) / view.scrollHeight;
    step = next;
    await tick();
    view.scrollLeft = fx * view.scrollWidth - px;
    view.scrollTop = fy * view.scrollHeight - py;
  }

  function click(e: MouseEvent) {
    if (!view) return;
    const r = view.getBoundingClientRect();
    void zoomTo(step === 0 ? 2 : 0, e.clientX - r.left, e.clientY - r.top);
  }
</script>

<figure class="photo">
  <div class="tools">
    <span class="muted small grow">Receipt photo</span>
    <button class="icon-btn" type="button" onclick={() => zoomTo(Math.max(0, step - 1))} disabled={step === 0} title="Zoom out">
      <span aria-hidden="true" class="sign">−</span><span class="visually-hidden">Zoom out</span>
    </button>
    <span class="small level" aria-live="polite">{Math.round(zoom * 100)}%</span>
    <button class="icon-btn" type="button" onclick={() => zoomTo(Math.min(STEPS.length - 1, step + 1))} disabled={step === STEPS.length - 1} title="Zoom in">
      <Icon name="plus" size={16} label="Zoom in" />
    </button>
    <a class="icon-btn" href={src} target="_blank" rel="noreferrer" title="Open the photo in a new tab"><Icon name="image" size={16} label="Open the photo in a new tab" /></a>
  </div>
  <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_noninteractive_element_interactions -->
  <div class="view" bind:this={view} class:zoomed={step > 0}>
    <img {src} alt="The scanned receipt" style:width="{zoom * 100}%" onclick={click} />
  </div>
</figure>

<style>
  .photo {
    margin: 0;
    display: flex;
    flex-direction: column;
    gap: 0.35rem;
    min-height: 0;
    height: 100%;
  }
  .tools {
    display: flex;
    align-items: center;
    gap: 0.25rem;
  }
  .sign {
    font-size: 1.2rem;
    line-height: 1;
    width: 16px;
    text-align: center;
  }
  .level {
    min-width: 2.8rem;
    text-align: center;
    color: var(--muted);
  }
  .view {
    flex: 1;
    min-height: 0;
    overflow: auto;
    border: 1px solid var(--border);
    border-radius: var(--radius-sm);
    background: var(--surface-2);
  }
  img {
    display: block;
    max-width: none;
    height: auto;
    cursor: zoom-in;
  }
  .zoomed img {
    cursor: zoom-out;
  }
</style>
