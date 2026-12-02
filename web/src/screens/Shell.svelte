<script lang="ts">
  import { app } from '../lib/app.svelte';
  import Icon from '../lib/components/Icon.svelte';
  import TimerBar from '../lib/components/TimerBar.svelte';
  import { link, router } from '../lib/router.svelte';
  import Expenses from './Expenses.svelte';
  import Lists from './Lists.svelte';
  import Meals from './Meals.svelte';
  import Plan from './Plan.svelte';
  import Settings from './Settings.svelte';

  const NAV = [
    { path: '/lists', label: 'Lists', icon: 'cart', key: '1' },
    { path: '/plan', label: 'Plan', icon: 'calendar', key: '2' },
    { path: '/meals', label: 'Meals', icon: 'meal', key: '3' },
    { path: '/expenses', label: 'Expenses', icon: 'wallet', key: '4' },
    { path: '/settings', label: 'Settings', icon: 'settings', key: '5' },
  ];

  const section = $derived(router.segments[0] ?? 'lists');

  $effect(() => {
    if (router.path === '/' || !NAV.some((n) => n.path === `/${section}`)) router.navigate('/lists', { replace: true });
  });

  const title = $derived(NAV.find((n) => n.path === `/${section}`)?.label ?? 'Tasky');
  $effect(() => {
    document.title = `${title} · ${app.session?.household.name ?? 'Tasky'}`;
  });

  /** Alt+1…5 switch sections. */
  function onkeydown(e: KeyboardEvent) {
    if (!e.altKey || e.ctrlKey || e.metaKey) return;
    const target = NAV.find((n) => n.key === e.key);
    if (target) {
      e.preventDefault();
      router.navigate(target.path);
    }
  }

  const status = $derived.by(() => {
    if (app.compatibility === 'app_outdated') return { text: 'Update needed', tone: 'error' };
    if (app.compatibility === 'server_outdated') return { text: 'Server too old', tone: 'error' };
    if (app.syncError) return { text: 'Offline · retrying', tone: 'error' };
    if (app.syncing || app.pending > 0) return { text: 'Syncing…', tone: 'busy' };
    if (app.live) return { text: 'Up to date · live', tone: 'ok' };
    return { text: 'Up to date', tone: 'ok' };
  });
</script>

<svelte:window {onkeydown} />

<div class="shell">
  <nav class="sidebar" aria-label="Main">
    <a class="brand" href="/lists" onclick={link}>
      <img src="/favicon.svg" alt="" width="32" height="32" />
      <span class="grow">
        <strong>Tasky</strong>
        <span class="household">{app.session?.household.name}</span>
      </span>
    </a>
    <ul>
      {#each NAV as n (n.path)}
        <li>
          <a href={n.path} onclick={link} aria-current={section === n.path.slice(1) ? 'page' : undefined} title="{n.label} (Alt+{n.key})">
            <Icon name={n.icon} />
            <span>{n.label}</span>
          </a>
        </li>
      {/each}
    </ul>
    <button class="status {status.tone}" type="button" onclick={() => app.syncNow()} title={app.syncError ?? 'Sync now'}>
      <span class="dot"></span>
      <span>{status.text}</span>
    </button>
  </nav>

  <main>
    {#if app.compatibility === 'app_outdated'}
      <div class="banner" role="alert">
        <span class="grow">Tasky on your server was updated. Reload the page to get the new version. Your changes are kept until then.</span>
        <button class="btn filled" type="button" onclick={() => location.reload()}>Reload</button>
      </div>
    {:else if app.compatibility === 'server_outdated'}
      <div class="banner" role="alert">
        <span class="grow">Your Tasky server needs an update to work with this web app. Whoever runs it has to update it.</span>
      </div>
    {/if}

    {#if !app.loaded}
      <div class="loading">
        {#if app.syncError}
          <p>Can’t load your household right now.</p>
          <p class="muted small">{app.syncError}</p>
          <button class="btn outlined" type="button" onclick={() => app.syncNow()}><Icon name="sync" size={18} /> Try again</button>
        {:else}
          <p class="muted">Loading your household…</p>
        {/if}
      </div>
    {:else if section === 'lists'}
      <Lists />
    {:else if section === 'plan'}
      <Plan />
    {:else if section === 'meals'}
      <Meals />
    {:else if section === 'expenses'}
      <Expenses />
    {:else if section === 'settings'}
      <Settings />
    {/if}
  </main>

  {#if !(section === 'meals' && router.segments[2] === 'cook')}
    <!-- Kitchen timers keep running outside cooking mode. -->
    <TimerBar floating />
  {/if}
</div>

<style>
  .shell {
    display: grid;
    grid-template-columns: 15rem 1fr;
    min-height: 100vh;
  }
  .sidebar {
    position: sticky;
    top: 0;
    height: 100vh;
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
    padding: 1rem 0.75rem;
    background: var(--surface-2);
    border-right: 1px solid var(--border);
  }
  .brand {
    display: flex;
    align-items: center;
    gap: 0.6rem;
    padding: 0.25rem 0.5rem 0.75rem;
    color: var(--text);
    text-decoration: none;
  }
  .brand strong {
    display: block;
    font-size: 1.05rem;
  }
  .household {
    display: block;
    font-size: 0.8rem;
    color: var(--muted);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  ul {
    list-style: none;
    margin: 0;
    padding: 0;
    display: grid;
    gap: 0.15rem;
  }
  ul a {
    display: flex;
    align-items: center;
    gap: 0.75rem;
    padding: 0.55rem 0.85rem;
    border-radius: 999px;
    color: var(--text);
    text-decoration: none;
    font-weight: 550;
  }
  ul a:hover {
    background: var(--surface-3);
  }
  ul a[aria-current='page'] {
    background: var(--accent);
    color: var(--on-accent);
  }
  .status {
    margin-top: auto;
    display: flex;
    align-items: center;
    gap: 0.5rem;
    padding: 0.5rem 0.85rem;
    border: 0;
    border-radius: 999px;
    background: transparent;
    color: var(--muted);
    font-size: 0.8rem;
    cursor: pointer;
    text-align: left;
  }
  .status:hover {
    background: var(--surface-3);
  }
  .dot {
    width: 0.55rem;
    height: 0.55rem;
    border-radius: 50%;
    background: var(--primary);
    flex: none;
  }
  .status.busy .dot {
    background: var(--sage);
    animation: pulse 1s infinite alternate;
  }
  .status.error .dot {
    background: var(--error);
  }
  @keyframes pulse {
    to {
      opacity: 0.3;
    }
  }
  main {
    min-width: 0;
  }
  .banner {
    display: flex;
    align-items: center;
    gap: 1rem;
    padding: 0.75rem 1.5rem;
    background: var(--error-soft);
    color: var(--text);
    border-bottom: 1px solid var(--border);
  }
  .loading {
    display: grid;
    place-items: center;
    align-content: center;
    gap: 0.5rem;
    min-height: 60vh;
    text-align: center;
  }
  .loading p {
    margin: 0;
  }

  @media (max-width: 760px) {
    .shell {
      grid-template-columns: 1fr;
    }
    .sidebar {
      position: sticky;
      z-index: 10;
      height: auto;
      flex-direction: row;
      align-items: center;
      padding: 0.4rem 0.5rem;
      border-right: 0;
      border-bottom: 1px solid var(--border);
      overflow-x: auto;
    }
    .brand {
      padding: 0 0.25rem;
    }
    .brand .grow {
      display: none;
    }
    ul {
      display: flex;
      gap: 0.1rem;
    }
    ul a {
      padding: 0.5rem 0.6rem;
    }
    ul a span {
      display: none;
    }
    ul a[aria-current='page'] span {
      display: inline;
    }
    .status {
      margin: 0 0 0 auto;
      flex: none;
    }
    .status span:not(.dot) {
      display: none;
    }
  }
</style>
