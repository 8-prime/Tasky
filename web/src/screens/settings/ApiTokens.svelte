<script lang="ts">
  import { ApiError } from '../../lib/api/http';
  import { ErrorCode } from '../../lib/api/tasky-api';
  import type { ApiToken, CreateApiTokenResponse } from '../../lib/api/tasky-api';
  import { app, errorMessage } from '../../lib/app.svelte';
  import { copyText } from '../../lib/clipboard';
  import Dialog from '../../lib/components/Dialog.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import { dialogs } from '../../lib/dialogs.svelte';
  import { curlExample, lastUsed, REST_API_DOCS_URL, sortTokens, validateTokenName } from '../../lib/domain/apiTokens';

  /** Token management needs a normal sign-in; an API token gets `403 forbidden`. */
  function tokenError(e: unknown): string {
    if (e instanceof ApiError && e.status === 403 && e.code === ErrorCode.Forbidden) {
      return 'API tokens can only be managed from a normal sign-in, not with an API token.';
    }
    return errorMessage(e);
  }

  let tokens = $state<ApiToken[] | undefined>(undefined);
  let listError = $state<string | undefined>(undefined);
  let now = $state(Date.now());

  async function load() {
    try {
      tokens = sortTokens(await app.apiTokens());
      listError = undefined;
      now = Date.now();
    } catch (e) {
      listError = tokenError(e);
    }
  }
  $effect(() => {
    void app.accessRevision;
    void load();
  });
  // Keeps "last used …" current while the page stays open.
  $effect(() => {
    const timer = setInterval(() => (now = Date.now()), 60_000);
    return () => clearInterval(timer);
  });

  const dateFmt = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium' });
  const dateTimeFmt = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' });

  // ----- create -----
  let name = $state('');
  let readOnly = $state(false);
  let creating = $state(false);
  let createError = $state<string | undefined>(undefined);
  let touched = $state(false);
  const nameCheck = $derived(validateTokenName(name));

  let created = $state<CreateApiTokenResponse | undefined>(undefined);
  const example = $derived(created && app.session ? curlExample(location.origin, app.session.household.id, created.token) : '');

  async function create(e: SubmitEvent) {
    e.preventDefault();
    touched = true;
    if (!nameCheck.ok || creating) return;
    creating = true;
    try {
      created = await app.createApiToken(nameCheck.name, readOnly);
      name = '';
      readOnly = false;
      touched = false;
      createError = undefined;
      void load();
    } catch (err) {
      createError = tokenError(err);
    } finally {
      creating = false;
    }
  }

  async function revoke(t: ApiToken) {
    const ok = await dialogs.confirm({
      title: `Revoke “${t.name}”?`,
      text: 'Scripts and assistants using this token lose access right away. This can’t be undone.',
      confirm: 'Revoke',
    });
    if (!ok) return;
    try {
      await app.revokeApiToken(t.id);
      app.toast(`Revoked “${t.name}”`);
      await load();
    } catch (e) {
      app.toast(tokenError(e), 'error');
    }
  }
</script>

<section id="api-tokens" class="card" aria-labelledby="api-tokens-title">
  <h2 id="api-tokens-title">API tokens</h2>
  <p class="help">
    API tokens let scripts or an AI assistant read and edit this household’s data. A token has full access, like a member, unless it’s
    read-only. It can’t change your account, sign-ins or invites.
    <a href={REST_API_DOCS_URL} target="_blank" rel="noopener noreferrer">REST API docs</a>
    · <a href="/api/v1/openapi.json" target="_blank" rel="noopener">OpenAPI spec</a>
  </p>

  <form class="create" onsubmit={create} novalidate>
    <label class="field name">
      Token name
      <input
        bind:value={name}
        placeholder="e.g. Recipe importer"
        autocomplete="off"
        aria-invalid={touched && !nameCheck.ok}
        aria-describedby={touched && !nameCheck.ok ? 'token-name-error' : undefined}
      />
    </label>
    <label class="check">
      <input type="checkbox" bind:checked={readOnly} />
      Read-only
    </label>
    <button class="btn filled" type="submit" disabled={creating}><Icon name="plus" size={18} /> Create token</button>
  </form>
  {#if touched && !nameCheck.ok}<p id="token-name-error" class="error-text">{nameCheck.error}</p>{/if}
  {#if createError}<p class="error-text" role="alert">{createError}</p>{/if}

  {#if listError}
    <p class="error-text">{listError}</p>
  {:else if !tokens}
    <p class="muted">Loading…</p>
  {:else if tokens.length === 0}
    <p class="muted">No API tokens yet.</p>
  {:else}
    <ul aria-label="Your API tokens">
      {#each tokens as t (t.id)}
        <li>
          <span class="grow">
            {t.name}
            {#if t.read_only}<span class="chip">Read-only</span>{:else}<span class="chip accent">Full access</span>{/if}
            <span class="muted small block">
              Created <span title={dateTimeFmt.format(t.created_at_ms)}>{dateFmt.format(t.created_at_ms)}</span>
              · <span title={dateTimeFmt.format(t.last_seen_at_ms)}>{lastUsed(t, now)}</span>
            </span>
          </span>
          <button class="btn" type="button" onclick={() => revoke(t)} aria-label={`Revoke ${t.name}`}>Revoke</button>
        </li>
      {/each}
    </ul>
    <p class="help">Last use is recorded to the hour.</p>
  {/if}
</section>

{#if created}
  <Dialog title="Your new API token" wide onclose={() => (created = undefined)} onsubmit={() => (created = undefined)}>
    <p class="once"><strong>Copy it now: you won’t see this token again.</strong> Tasky only keeps a fingerprint of it.</p>
    <div class="secret">
      <code aria-label="API token">{created.token}</code>
      <!-- svelte-ignore a11y_autofocus -->
      <button class="btn outlined" type="button" autofocus onclick={() => copyText(created!.token, 'Token copied')}>
        <Icon name="copy" size={18} /> Copy token
      </button>
    </div>
    <p class="muted small">
      “{created.api_token.name}” · {created.api_token.read_only ? 'read-only' : 'full access'}
    </p>
    <h3>Try it</h3>
    <p class="help">Lists this household’s meals. Send the token the same way to every REST API route.</p>
    <div class="secret">
      <code aria-label="Example request">{example}</code>
      <button class="btn outlined" type="button" onclick={() => copyText(example, 'Example copied')}>
        <Icon name="copy" size={18} /> Copy example
      </button>
    </div>
    {#snippet actions()}
      <button type="submit" class="btn filled">Done</button>
    {/snippet}
  </Dialog>
{/if}

<style>
  .create {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-end;
    gap: 0.75rem;
  }
  .create .name {
    flex: 1 1 14rem;
  }
  .check {
    display: flex;
    align-items: center;
    gap: 0.4rem;
    min-height: 2.4rem;
    cursor: pointer;
  }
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
  li .chip {
    margin-left: 0.3rem;
  }
  .block {
    display: block;
  }
  h3 {
    margin: 0.25rem 0 0;
  }
  .once {
    margin: 0;
    padding: 0.6rem 0.8rem;
    border-radius: var(--radius-sm);
    background: var(--error-soft);
  }
  .secret {
    display: grid;
    gap: 0.5rem;
    justify-items: start;
  }
  .secret code {
    display: block;
    width: 100%;
    box-sizing: border-box;
    padding: 0.6rem 0.75rem;
    border-radius: var(--radius-sm);
    background: var(--surface-2);
    font-family: ui-monospace, monospace;
    font-size: 0.85rem;
    word-break: break-all;
    user-select: all;
  }
  p {
    margin: 0;
  }
</style>
