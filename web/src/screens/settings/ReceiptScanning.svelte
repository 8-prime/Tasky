<script lang="ts">
  import { untrack } from 'svelte';
  import { ApiError } from '../../lib/api/http';
  import { ErrorCode, type ReceiptModel, type ReceiptProviderSettings, type ReceiptProviderTestResult, type UpdateReceiptProviderRequest } from '../../lib/api/tasky-api';
  import { app, errorMessage } from '../../lib/app.svelte';
  import Icon from '../../lib/components/Icon.svelte';
  import { dialogs } from '../../lib/dialogs.svelte';
  import { modelLabel, receiptErrorMessage, testResultText } from '../../lib/domain/receipts';
  import ModelPicker from './ModelPicker.svelte';

  /**
   * Receipt scanning in the household section: the owner sets up an OpenRouter key and model
   * (docs/API.md, "Receipt scanning"); everyone else sees whether it's on.
   */
  const uid = $props.id();
  let settings = $state<ReceiptProviderSettings | undefined>(undefined);
  /** The server has receipt scanning turned off: nothing to show. */
  let off = $state(false);
  let loadError = $state('');

  let editing = $state(false);
  let models = $state<ReceiptModel[] | undefined>(undefined);
  let modelsError = $state('');
  let apiKey = $state('');
  let model = $state('');
  let fallback = $state('');
  /** The fallback follows the model's suggestion until the user picks one. */
  let fallbackAuto = $state(true);
  let saving = $state(false);
  let formError = $state('');

  let testing = $state(false);
  let testResult = $state<ReceiptProviderTestResult | undefined>(undefined);
  let testError = $state('');

  const owner = $derived(app.isOwner);
  const ownerName = $derived(app.members.find((m) => m.role === 'owner')?.display_name ?? 'The household owner');

  const message = (e: unknown) => receiptErrorMessage(e, 'setup', true) ?? errorMessage(e);

  // Again when the household changes (e.g. the owner set it up on another device).
  $effect(() => {
    void app.household;
    untrack(load);
  });

  async function load() {
    try {
      settings = await app.receiptProvider();
      off = false;
      loadError = '';
      if (!settings.configured && app.isOwner && !editing) void edit();
    } catch (e) {
      if (e instanceof ApiError && e.code === ErrorCode.NotFound) off = true;
      else loadError = errorMessage(e);
    }
  }

  async function edit() {
    editing = true;
    formError = '';
    apiKey = '';
    model = settings?.model ?? '';
    fallback = settings?.fallback_model ?? '';
    fallbackAuto = !settings?.configured;
    if (!models) {
      try {
        models = await app.receiptModels();
        modelsError = '';
      } catch (e) {
        modelsError = message(e);
        return;
      }
    }
    if (!model && models[0]) {
      model = models[0].id;
      fallback = models[0].suggested_fallback ?? '';
    }
  }

  function modelPicked(id: string) {
    if (fallbackAuto) fallback = models?.find((m) => m.id === id)?.suggested_fallback ?? '';
    if (fallback === id) fallback = '';
  }

  const needsKey = $derived(!settings?.configured);
  const canSave = $derived(!saving && model !== '' && (!needsKey || apiKey.trim() !== ''));

  async function save() {
    if (!canSave) return;
    saving = true;
    formError = '';
    try {
      const req: UpdateReceiptProviderRequest = { model, fallback_model: fallback && fallback !== model ? fallback : undefined };
      if (apiKey.trim()) req.api_key = apiKey.trim();
      const wasOn = settings?.configured;
      settings = await app.setReceiptProvider(req);
      editing = false;
      apiKey = '';
      testResult = undefined;
      testError = '';
      app.toast(wasOn ? 'Receipt scanning updated' : 'Receipt scanning is on');
    } catch (e) {
      formError = message(e);
    } finally {
      saving = false;
    }
  }

  async function test() {
    testing = true;
    testResult = undefined;
    testError = '';
    try {
      testResult = await app.testReceiptProvider();
    } catch (e) {
      testError = message(e);
    } finally {
      testing = false;
    }
  }

  async function remove() {
    const ok = await dialogs.confirm({
      title: 'Turn off receipt scanning?',
      text: 'The OpenRouter key is deleted from the server. Nobody in the household can scan receipts until you set it up again.',
      confirm: 'Turn off',
    });
    if (!ok) return;
    try {
      await app.removeReceiptProvider();
      settings = { configured: false };
      testResult = undefined;
      testError = '';
      void edit();
    } catch (e) {
      app.toast(message(e), 'error');
    }
  }
</script>

{#if !off}
  <div class="receipts" id="receipt-scanning">
    <h3>Receipt scanning</h3>
    {#if loadError}
      <p class="error-text">Couldn’t load the receipt scanning setup: {loadError}</p>
    {:else if settings}
      <p>
        {#if settings.configured && settings.model}
          On, using <strong title={settings.model}>{modelLabel(settings.model)}</strong>{#if settings.fallback_model}, then
            <span title={settings.fallback_model}>{modelLabel(settings.fallback_model)}</span>{/if}.
          <span class="muted">Members can scan a receipt when they add an expense.</span>
        {:else}
          Off.
          {#if !owner}<span class="muted">{ownerName} can set it up here with an OpenRouter key, so you can scan receipts when you add an expense.</span>{/if}
        {/if}
      </p>
      {#if owner}
        {#if settings.configured && !editing}
          {#if settings.key_hint}<p class="muted small">OpenRouter key: <code>{settings.key_hint}</code></p>{/if}
          <div class="row wrap">
            <button class="btn outlined" type="button" onclick={test} disabled={testing}><Icon name="check" size={18} /> Test connection</button>
            <button class="btn" type="button" onclick={edit}><Icon name="edit" size={18} /> Change</button>
            <button class="btn danger" type="button" onclick={remove}><Icon name="trash" size={18} /> Remove</button>
          </div>
          {#if testing}
            <p class="row" role="status"><span class="spinner"></span> Reading a sample receipt… This takes up to half a minute and costs one scan.</p>
          {:else if testResult}
            <p class:ok={testResult.ok} class:error-text={!testResult.ok} role="status">{testResultText(testResult)}</p>
          {:else if testError}
            <p class="error-text" role="alert">{testError}</p>
          {/if}
        {:else if editing}
          <form
            class="setup"
            onsubmit={(e) => {
              e.preventDefault();
              void save();
            }}
          >
            <p class="help">
              Members can photograph a receipt and get its lines to split. The photo is read by a vision model through
              <a href="https://openrouter.ai" target="_blank" rel="noreferrer">OpenRouter</a>, paid with your own key: create one at
              <a href="https://openrouter.ai/settings/keys" target="_blank" rel="noreferrer">openrouter.ai/settings/keys</a> and give it a credit limit (a
              few dollars last for hundreds of receipts). The key is stored on this server and only used for this household’s receipts.
            </p>
            <label class="field">
              OpenRouter API key
              <input
                type="password"
                bind:value={apiKey}
                autocomplete="off"
                spellcheck="false"
                placeholder={settings.key_hint ? `Keep ${settings.key_hint}` : 'sk-or-v1-…'}
                aria-describedby="{uid}-key-help"
              />
            </label>
            <p class="help" id="{uid}-key-help">
              {settings.key_hint ? 'Leave empty to keep the current key.' : 'The key can’t be read back, only replaced.'}
            </p>
            {#if modelsError}
              <p class="error-text">Couldn’t load OpenRouter’s models: {modelsError}</p>
              <div><button class="btn" type="button" onclick={() => ((models = undefined), edit())}>Try again</button></div>
            {:else if !models}
              <p class="row muted"><span class="spinner"></span> Loading OpenRouter’s models…</p>
            {:else}
              <ModelPicker {models} bind:value={model} label="Model" onpick={modelPicked} />
              <ModelPicker
                models={models.filter((m) => m.id !== model)}
                bind:value={fallback}
                label="Fallback model (optional)"
                none="None"
                onpick={() => (fallbackAuto = false)}
              />
              <p class="help">OpenRouter tries the fallback when the first model is down or busy. Costs are estimates for one receipt.</p>
            {/if}
            {#if formError}<p class="error-text" role="alert">{formError}</p>{/if}
            <div class="row wrap">
              <button class="btn filled" type="submit" disabled={!canSave || !models}>
                {#if saving}<span class="spinner"></span> Checking the key…{:else}{settings.configured ? 'Save' : 'Turn on'}{/if}
              </button>
              {#if settings.configured}<button class="btn" type="button" onclick={() => (editing = false)} disabled={saving}>Cancel</button>{/if}
            </div>
          </form>
        {/if}
      {/if}
    {/if}
  </div>
{/if}

<style>
  .receipts {
    display: grid;
    gap: 0.6rem;
    padding-top: 0.75rem;
    border-top: 1px solid var(--border);
    scroll-margin-top: 1rem;
  }
  .setup {
    display: grid;
    gap: 0.6rem;
  }
  .wrap {
    flex-wrap: wrap;
  }
  .ok {
    color: var(--primary);
    font-weight: 550;
  }
  code {
    font-family: ui-monospace, monospace;
  }
</style>
