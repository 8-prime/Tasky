<script lang="ts">
  import { app } from './lib/app.svelte';
  import GlobalDialogs from './lib/components/GlobalDialogs.svelte';
  import Toasts from './lib/components/Toasts.svelte';
  import Login from './screens/Login.svelte';
  import Shell from './screens/Shell.svelte';
</script>

{#if app.session}
  <Shell />
{:else}
  <Login />
{/if}
<GlobalDialogs />
<Toasts />
