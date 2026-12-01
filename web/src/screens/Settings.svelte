<script lang="ts">
  import { app } from '../lib/app.svelte';
  import Account from './settings/Account.svelte';
  import ApiTokens from './settings/ApiTokens.svelte';
  import Household from './settings/Household.svelte';
  import Stores from './settings/Stores.svelte';

  // /settings#stores (from the list) scrolls to that section once it's rendered.
  $effect(() => {
    if (location.hash) document.getElementById(location.hash.slice(1))?.scrollIntoView();
  });

  function ago(ms: number | undefined) {
    if (!ms) return 'never';
    return new Intl.DateTimeFormat(undefined, { timeStyle: 'medium' }).format(ms);
  }
</script>

<div class="page settings">
  <div class="page-header"><h1>Settings</h1></div>
  <nav class="toc" aria-label="Sections">
    <a href="#household">Household</a>
    <a href="#stores">Stores &amp; categories</a>
    <a href="#account">Account</a>
    <a href="#api-tokens">API tokens</a>
    <a href="#sync">Sync</a>
  </nav>
  <Household />
  <Stores />
  <Account />
  <ApiTokens />

  <section id="sync" class="card">
    <h2>Sync</h2>
    <p>Last synced: {ago(app.lastSyncAt)}</p>
    <p>{app.live ? 'Live updates: connected' : 'Live updates: not connected'}</p>
    {#if app.pending > 0}<p>{app.pending} {app.pending === 1 ? 'change' : 'changes'} waiting to be sent</p>{/if}
    {#if app.syncError}<p class="error-text">Last sync failed: {app.syncError}</p>{/if}
    <p class="help">This web app works online only and keeps nothing in the browser besides your sign-in. Use the Android app for offline use.</p>
    <div><button class="btn outlined" type="button" onclick={() => app.syncNow()}>Sync now</button></div>
  </section>
</div>

<style>
  .settings {
    max-width: 56rem;
    display: grid;
    gap: 1.25rem;
  }
  .settings .page-header {
    margin: 0;
  }
  .toc {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
  }
  .toc a {
    padding: 0.25rem 0.75rem;
    border-radius: 999px;
    background: var(--surface-2);
    text-decoration: none;
    font-size: 0.85rem;
    font-weight: 600;
  }
  :global(.settings section.card) {
    padding: 1.25rem 1.5rem;
    display: grid;
    gap: 0.75rem;
    scroll-margin-top: 1rem;
  }
  :global(.settings section.card p) {
    margin: 0;
  }
</style>
