<script lang="ts">
  import type { Session } from '../../lib/api/tasky-api';
  import { app, errorMessage } from '../../lib/app.svelte';
  import Dialog from '../../lib/components/Dialog.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import { dialogs } from '../../lib/dialogs.svelte';
  import { deviceSessions } from '../../lib/domain/apiTokens';

  let sessions = $state<Session[] | undefined>(undefined);
  let sessionsError = $state<string | undefined>(undefined);

  async function loadSessions() {
    try {
      // API tokens are sessions too; they're listed under “API tokens”.
      sessions = deviceSessions(await app.sessions()).sort((a, b) => Number(b.current) - Number(a.current) || b.last_seen_at_ms - a.last_seen_at_ms);
      sessionsError = undefined;
    } catch (e) {
      sessionsError = errorMessage(e);
    }
  }
  $effect(() => {
    void loadSessions();
  });

  const fmt = (ms: number) => new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' }).format(ms);

  async function changeName() {
    const name = await dialogs.prompt({ title: 'Change your name', label: 'Your name', initial: app.session?.user.display_name ?? '', maxLength: 64 });
    if (!name?.trim()) return;
    try {
      await app.updateDisplayName(name);
    } catch (e) {
      app.toast(errorMessage(e), 'error');
    }
  }

  async function revoke(s: Session) {
    if (!(await dialogs.confirm({ title: `Sign out “${s.device_name}”?`, text: 'That device has to sign in again to use Tasky.', confirm: 'Sign out' }))) return;
    try {
      await app.revokeSession(s.id);
      await loadSessions();
    } catch (e) {
      app.toast(errorMessage(e), 'error');
    }
  }

  async function logout() {
    const pending = app.pending;
    const text =
      'This browser forgets the household data. Sign in again any time to get it back.' +
      (pending > 0 ? ` ${pending} ${pending === 1 ? 'change hasn’t' : 'changes haven’t'} reached the server yet and will be lost.` : '');
    if (await dialogs.confirm({ title: 'Sign out?', text, confirm: 'Sign out', danger: false })) await app.logout();
  }

  // ----- password -----
  let changingPassword = $state(false);
  let current = $state('');
  let next = $state('');
  let pwError = $state<string | undefined>(undefined);
  async function savePassword() {
    if (next.length < 8 || !current) return;
    try {
      await app.changePassword(current, next);
      changingPassword = false;
      current = next = '';
      pwError = undefined;
      app.toast('Password changed. Your other devices and API tokens were signed out.');
      void loadSessions();
    } catch (e) {
      pwError = errorMessage(e);
    }
  }

  // ----- delete account -----
  let deleting = $state(false);
  let deletePassword = $state('');
  let deleteError = $state<string | undefined>(undefined);
  async function deleteAccount() {
    if (!deletePassword) return;
    try {
      await app.deleteAccount(deletePassword);
    } catch (e) {
      deleteError = errorMessage(e);
    }
  }
</script>

<section id="account" class="card">
  <div class="row">
    <h2 class="grow">Account</h2>
    <button class="btn outlined" type="button" onclick={logout}><Icon name="logout" size={18} /> Sign out</button>
  </div>
  <p>
    <strong>{app.session?.user.display_name}</strong>
    <span class="muted">· signed in as @{app.session?.user.username}</span>
  </p>
  <div class="row wrap">
    <button class="btn" type="button" onclick={changeName}>Change your name</button>
    <button class="btn" type="button" onclick={() => (changingPassword = true)}>Change password</button>
  </div>

  <h3>Signed-in devices</h3>
  {#if sessionsError}
    <p class="error-text">{sessionsError}</p>
  {:else if !sessions}
    <p class="muted">Loading…</p>
  {:else}
    <ul>
      {#each sessions as s (s.id)}
        <li>
          <span class="grow">
            {s.device_name}
            {#if s.current}<span class="chip accent">This browser</span>{/if}
            <span class="muted small block">Signed in {fmt(s.created_at_ms)} · last used {fmt(s.last_seen_at_ms)}</span>
          </span>
          {#if !s.current}<button class="btn" type="button" onclick={() => revoke(s)}>Sign out</button>{/if}
        </li>
      {/each}
    </ul>
  {/if}

  <div><button class="btn danger" type="button" onclick={() => (deleting = true)}>Delete account</button></div>
</section>

{#if changingPassword}
  <Dialog title="Change password" onclose={() => (changingPassword = false)} onsubmit={savePassword}>
    <!-- svelte-ignore a11y_autofocus -->
    <label class="field">Current password<input type="password" bind:value={current} autocomplete="current-password" autofocus /></label>
    <label class="field">
      New password
      <input type="password" bind:value={next} autocomplete="new-password" aria-invalid={next !== '' && next.length < 8} />
      <span class="help">At least 8 characters. Other devices are signed out.</span>
    </label>
    {#if pwError}<p class="error-text">{pwError}</p>{/if}
    {#snippet actions()}
      <button type="button" class="btn" onclick={() => (changingPassword = false)}>Cancel</button>
      <button type="submit" class="btn filled" disabled={!current || next.length < 8}>Change password</button>
    {/snippet}
  </Dialog>
{/if}

{#if deleting}
  <Dialog title="Delete your account?" onclose={() => (deleting = false)} onsubmit={deleteAccount}>
    <p style="margin: 0">
      {app.members.length <= 1
        ? 'You are the only member, so the household and everything in it (lists, meals, plans and expenses) are deleted for good. This can’t be undone.'
        : 'Your account, your signed-in devices and meals planned only for you are deleted for good. Shared lists, meals and expenses stay with the other members, without your name. This can’t be undone.'}
    </p>
    <!-- svelte-ignore a11y_autofocus -->
    <label class="field">Your password<input type="password" bind:value={deletePassword} autocomplete="current-password" autofocus /></label>
    {#if deleteError}<p class="error-text">{deleteError}</p>{/if}
    {#snippet actions()}
      <button type="button" class="btn" onclick={() => (deleting = false)}>Cancel</button>
      <button type="submit" class="btn filled danger" disabled={!deletePassword}>Delete for good</button>
    {/snippet}
  </Dialog>
{/if}

<style>
  ul {
    list-style: none;
    margin: 0;
    padding: 0;
    display: grid;
    gap: 0.6rem;
  }
  li {
    display: flex;
    align-items: center;
    gap: 0.5rem;
  }
  .block {
    display: block;
  }
  .wrap {
    flex-wrap: wrap;
  }
</style>
