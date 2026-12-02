<script lang="ts">
  import { initial, mealTile } from '../mealVisuals';

  /**
   * A meal's picture, or its initial on a colored tile when there's none or it fails to load.
   * The image is a link to another site: loaded lazily and without sending a referrer.
   */
  let { url, name, size }: { url?: string; name: string; size?: 'small' | 'card' | 'hero' } = $props();

  let failed = $state<string | undefined>(undefined);
  const show = $derived(!!url && failed !== url);
  const tile = $derived(mealTile(name));
</script>

<div class="frame size-{size ?? 'card'}" style:--tile-bg={tile.bg} style:--tile-fg={tile.fg}>
  {#if show}
    <img src={url} alt="" loading="lazy" decoding="async" referrerpolicy="no-referrer" onerror={() => (failed = url)} />
  {:else}
    <span class="initial" aria-hidden="true">{initial(name)}</span>
  {/if}
</div>

<style>
  .frame {
    position: relative;
    overflow: hidden;
    background: var(--tile-bg);
    color: var(--tile-fg);
    display: grid;
    place-items: center;
    width: 100%;
    height: 100%;
  }
  img {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .initial {
    font-weight: 700;
    font-size: 2.6rem;
    line-height: 1;
    user-select: none;
  }
  .size-small .initial {
    font-size: 0.9rem;
  }
  .size-hero .initial {
    font-size: 5rem;
  }
</style>
