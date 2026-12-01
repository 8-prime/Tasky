<script lang="ts">
  import { UNIT_CODES } from '../domain/units';

  /** A unit code from the recommended list, or any text. */
  let { value = $bindable('') }: { value?: string } = $props();
  const id = $props.id();
</script>

<label class="field">
  Unit
  <input bind:value list="{id}-units" autocomplete="off" maxlength="32" placeholder="g, kg, ml, pcs…" />
</label>
<datalist id="{id}-units">
  {#each UNIT_CODES as u (u)}<option value={u}></option>{/each}
</datalist>
