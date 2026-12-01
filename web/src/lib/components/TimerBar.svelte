<script lang="ts">
  import { app } from '../app.svelte';
  import { formatClock } from '../domain/kitchenTimers';
  import { timers } from '../kitchenTimers.svelte';
  import { link } from '../router.svelte';
  import Icon from './Icon.svelte';

  /**
   * Running kitchen timers with pause / +1 min / cancel, and an alert for each finished one.
   * [floating]: the small dock shown outside cooking mode, with links back to the recipe.
   */
  let { floating = false }: { floating?: boolean } = $props();

  const mealName = (id: string) => app.db.mealsById.get(id)?.name ?? 'Recipe';
</script>

{#if timers.list.length}
  <section class="timers" class:floating aria-label="Kitchen timers">
    {#each timers.ringing as t (t.id)}
      <div class="alert" role="alert">
        <Icon name="clock" size={22} />
        <strong class="grow">{t.name || 'Timer'} is done!</strong>
        <button class="btn outlined" type="button" onclick={() => timers.addMinute(t.id)}>+1 min</button>
        <button class="btn filled" type="button" onclick={() => timers.cancel(t.id)}>OK</button>
      </div>
    {/each}
    <ul>
      {#each timers.list.filter((t) => !t.finished) as t (t.id)}
        {@const left = timers.remaining(t)}
        <li class:paused={t.endsAt == null}>
          <div class="ring" style:--p={1 - left / Math.max(t.totalMs, 1)} aria-hidden="true"></div>
          <div class="text">
            <span class="name">
              {#if floating}<a href="/meals/{t.mealId}/cook" onclick={link} title="Back to {mealName(t.mealId)}">{t.name || 'Timer'}</a>{:else}{t.name || 'Timer'}{/if}
            </span>
            <span class="clock" aria-label="{formatClock(left)} left">{formatClock(left)}</span>
          </div>
          {#if t.endsAt == null}
            <button class="icon-btn" type="button" onclick={() => timers.resume(t.id)} title="Resume"><Icon name="play" size={18} label="Resume" /></button>
          {:else}
            <button class="icon-btn pause" type="button" onclick={() => timers.pause(t.id)} title="Pause" aria-label="Pause">❚❚</button>
          {/if}
          <button class="icon-btn small" type="button" onclick={() => timers.addMinute(t.id)} title="Add a minute">+1</button>
          <button class="icon-btn" type="button" onclick={() => timers.cancel(t.id)} title="Cancel timer"><Icon name="close" size={18} label="Cancel timer" /></button>
        </li>
      {/each}
    </ul>
  </section>
{/if}

<style>
  .timers {
    display: grid;
    gap: 0.5rem;
  }
  .floating {
    position: fixed;
    right: 1rem;
    bottom: 1rem;
    z-index: 40;
    max-width: min(26rem, calc(100vw - 2rem));
  }
  .alert {
    display: flex;
    align-items: center;
    gap: 0.6rem;
    padding: 0.7rem 0.9rem;
    border-radius: var(--radius);
    background: var(--accent);
    color: var(--on-accent);
    box-shadow: var(--shadow);
    font-size: 1.1rem;
    animation: pulse 1s ease-in-out infinite alternate;
  }
  .alert .btn.outlined {
    color: inherit;
    border-color: currentColor;
  }
  @keyframes pulse {
    to {
      transform: scale(1.015);
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .alert {
      animation: none;
    }
  }
  ul {
    list-style: none;
    margin: 0;
    padding: 0;
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
  }
  li {
    display: flex;
    align-items: center;
    gap: 0.35rem;
    padding: 0.35rem 0.4rem 0.35rem 0.6rem;
    border: 1px solid var(--border);
    border-radius: 999px;
    background: var(--surface);
    box-shadow: var(--shadow);
  }
  .ring {
    width: 1.4rem;
    height: 1.4rem;
    border-radius: 50%;
    background: conic-gradient(var(--primary) calc(var(--p) * 360deg), var(--primary-soft) 0);
    flex: none;
  }
  .text {
    display: grid;
    line-height: 1.15;
    min-width: 4.5rem;
  }
  .name {
    font-size: 0.8rem;
    color: var(--muted);
    max-width: 12rem;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .clock {
    font-size: 1.25rem;
    font-weight: 700;
    font-variant-numeric: tabular-nums;
  }
  .paused .clock {
    color: var(--muted);
  }
  .pause,
  .small {
    font-size: 0.8rem;
    font-weight: 700;
  }
</style>
