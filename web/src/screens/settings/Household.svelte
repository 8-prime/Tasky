<script lang="ts">
  import type { InviteResponse } from '../../lib/api/tasky-api';
  import { app, errorMessage } from '../../lib/app.svelte';
  import { copyText } from '../../lib/clipboard';
  import Icon from '../../lib/components/Icon.svelte';
  import { dialogs } from '../../lib/dialogs.svelte';
  import ReceiptScanning from './ReceiptScanning.svelte';

  let invite = $state<InviteResponse | undefined>(undefined);
  let busy = $state(false);

  async function rename() {
    const name = await dialogs.prompt({ title: 'Rename household', label: 'Household name', initial: app.session?.household.name ?? '' });
    if (!name?.trim()) return;
    try {
      await app.renameHousehold(name);
    } catch (e) {
      app.toast(errorMessage(e), 'error');
    }
  }

  async function createInvite() {
    busy = true;
    try {
      invite = await app.createInvite();
    } catch (e) {
      app.toast(errorMessage(e), 'error');
    } finally {
      busy = false;
    }
  }

  const expires = $derived(invite ? new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' }).format(invite.expires_at_ms) : '');
  const inviteText = $derived(
    invite ? `Join our household on Tasky.\nServer: ${location.origin}\nInvite code: ${invite.code}\ntasky://join?server=${encodeURIComponent(location.origin)}&code=${invite.code}` : '',
  );
</script>

<section id="household" class="card">
  <div class="row">
    <h2 class="grow">{app.session?.household.name}</h2>
    <button class="btn" type="button" onclick={rename}><Icon name="edit" size={18} /> Rename household</button>
  </div>
  <h3>{app.members.length} {app.members.length === 1 ? 'member' : 'members'}</h3>
  <ul>
    {#each app.members as m (m.user_id)}
      <li>
        <Icon name="user" size={18} />
        <span class="grow">
          {m.display_name}{m.user_id === app.me ? ' (you)' : ''}
          <span class="muted small">@{m.username}{m.role === 'owner' ? ' · created the household' : ''}</span>
        </span>
      </li>
    {/each}
  </ul>
  <div>
    <button class="btn filled" type="button" onclick={createInvite} disabled={busy}><Icon name="users" size={18} /> Invite someone</button>
  </div>
  {#if invite}
    <div class="invite">
      <p class="code">{invite.code}</p>
      <p class="help">Enter this code in Tasky (on this server: {location.origin}) under “Join with an invite code”. Works once, until {expires}.</p>
      <div><button class="btn outlined" type="button" onclick={() => copyText(inviteText, 'Invite copied')}><Icon name="copy" size={18} /> Copy invite</button></div>
    </div>
  {/if}
  <ReceiptScanning />
</section>

<style>
  ul {
    list-style: none;
    margin: 0;
    padding: 0;
    display: grid;
    gap: 0.4rem;
  }
  li {
    display: flex;
    gap: 0.6rem;
    align-items: center;
  }
  li .small {
    margin-left: 0.4rem;
  }
  .invite {
    display: grid;
    gap: 0.5rem;
    padding: 1rem;
    border-radius: var(--radius);
    background: var(--surface-2);
  }
  .code {
    font-size: 1.8rem;
    font-weight: 700;
    letter-spacing: 0.12em;
    font-family: ui-monospace, monospace;
  }
</style>
