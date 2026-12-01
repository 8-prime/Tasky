<script lang="ts">
  import { app, errorMessage } from '../lib/app.svelte';

  type Mode = 'login' | 'join' | 'create';
  let mode = $state<Mode>('login');
  let username = $state('');
  let password = $state('');
  let displayName = $state('');
  let inviteCode = $state('');
  let setupToken = $state('');
  let householdName = $state('');
  let busy = $state(false);
  let error = $state<string | undefined>(undefined);
  let showPassword = $state(false);

  const usernameOk = $derived(/^[A-Za-z0-9._-]{3,32}$/.test(username.trim()));
  const passwordOk = $derived(password.length >= 8);
  const displayOk = $derived(displayName.trim().length >= 1 && displayName.trim().length <= 64);

  const valid = $derived(
    mode === 'login'
      ? username.trim() !== '' && password !== ''
      : usernameOk && passwordOk && displayOk && (mode === 'join' ? inviteCode.trim() !== '' : setupToken.trim() !== '' && householdName.trim() !== ''),
  );

  async function submit(e: SubmitEvent) {
    e.preventDefault();
    if (!valid || busy) return;
    busy = true;
    error = undefined;
    try {
      if (mode === 'login') await app.login(username, password);
      else if (mode === 'join') await app.join(inviteCode, username, displayName, password);
      else await app.createHousehold(setupToken, householdName, username, displayName, password);
    } catch (err) {
      error = errorMessage(err);
    } finally {
      busy = false;
    }
  }

  function switchTo(m: Mode) {
    mode = m;
    error = undefined;
  }
</script>

<div class="wrap">
  <div class="card panel">
    <div class="head">
      <img src="/favicon.svg" alt="" width="56" height="56" />
      <div>
        <h1>Tasky</h1>
        <p class="muted">Meal plans and shared shopping lists for your household.</p>
      </div>
    </div>

    <div class="tabs" role="tablist" aria-label="How do you want to start?">
      <button role="tab" type="button" aria-selected={mode === 'login'} onclick={() => switchTo('login')}>Sign in</button>
      <button role="tab" type="button" aria-selected={mode === 'join'} onclick={() => switchTo('join')}>Join with an invite code</button>
      <button role="tab" type="button" aria-selected={mode === 'create'} onclick={() => switchTo('create')}>Create a household</button>
    </div>

    {#if app.signedOutReason}
      <p class="notice" role="status">{app.signedOutReason}</p>
    {/if}

    <form onsubmit={submit}>
      {#if mode === 'create'}
        <p class="help">You run the server and need the creation token from its log: “household creation token: tsk_…”.</p>
        <label class="field">Household creation token<input bind:value={setupToken} autocomplete="off" spellcheck="false" /></label>
        <label class="field">Household name<input bind:value={householdName} maxlength="200" /></label>
      {:else if mode === 'join'}
        <p class="help">Someone in your household invited you.</p>
        <label class="field">Invite code<input bind:value={inviteCode} autocomplete="off" spellcheck="false" placeholder="XXXX-XXXX" /></label>
      {/if}
      {#if mode !== 'login'}
        <label class="field">
          Your name
          <input bind:value={displayName} autocomplete="name" maxlength="64" />
          <span class="help">Shown to others in your household.</span>
        </label>
      {/if}
      <label class="field">
        Username
        <!-- svelte-ignore a11y_autofocus -->
        <input
          bind:value={username}
          autocomplete="username"
          autocapitalize="none"
          spellcheck="false"
          autofocus
          aria-invalid={mode !== 'login' && username !== '' && !usernameOk}
        />
        {#if mode !== 'login'}<span class="help">3–32 characters: letters, digits, dot, dash or underscore.</span>{/if}
      </label>
      <div class="field">
        <label for="login-password">Password</label>
        <span class="row">
          <input
            id="login-password"
            bind:value={password}
            type={showPassword ? 'text' : 'password'}
            autocomplete={mode === 'login' ? 'current-password' : 'new-password'}
            aria-invalid={mode !== 'login' && password !== '' && !passwordOk}
          />
          <button type="button" class="btn" onclick={() => (showPassword = !showPassword)} aria-pressed={showPassword}>
            {showPassword ? 'Hide' : 'Show'}
          </button>
        </span>
        {#if mode !== 'login'}<span class="help">At least 8 characters.</span>{/if}
      </div>
      {#if error}<p class="error-text" role="alert">{error}</p>{/if}
      <button class="btn filled submit" type="submit" disabled={!valid || busy}>
        {busy ? 'Please wait…' : mode === 'login' ? 'Sign in' : mode === 'join' ? 'Join household' : 'Create household'}
      </button>
    </form>
  </div>
  <p class="footer muted small">
    <a href="/privacy">Privacy policy</a> · <a href="/delete-account">Delete an account</a>
  </p>
</div>

<style>
  .wrap {
    min-height: 100vh;
    display: grid;
    place-items: center;
    align-content: center;
    padding: 2rem 1rem;
    gap: 1rem;
  }
  .panel {
    width: min(28rem, 100%);
    padding: 2rem;
    display: grid;
    gap: 1.25rem;
    box-shadow: var(--shadow);
  }
  .head {
    display: flex;
    gap: 1rem;
    align-items: center;
  }
  .head p {
    margin: 0.2rem 0 0;
  }
  .tabs {
    display: flex;
    flex-wrap: wrap;
    gap: 0.25rem;
    background: var(--surface-2);
    padding: 0.25rem;
    border-radius: 999px;
  }
  .tabs button {
    flex: 1 1 auto;
    border: 0;
    background: transparent;
    padding: 0.4rem 0.6rem;
    border-radius: 999px;
    font-size: 0.85rem;
    font-weight: 600;
    color: var(--muted);
    cursor: pointer;
  }
  .tabs button[aria-selected='true'] {
    background: var(--surface);
    color: var(--text);
    box-shadow: 0 1px 2px rgb(0 0 0 / 0.1);
  }
  form {
    display: grid;
    gap: 0.9rem;
  }
  .submit {
    margin-top: 0.25rem;
    width: 100%;
  }
  .notice {
    margin: 0;
    padding: 0.6rem 0.8rem;
    border-radius: var(--radius-sm);
    background: var(--primary-soft);
  }
  .footer a {
    color: var(--muted);
  }
</style>
