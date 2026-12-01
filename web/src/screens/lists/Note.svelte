<script lang="ts">
  import { app } from '../../lib/app.svelte';
  import type { ListRow } from '../../lib/domain/rows';
  import { noteText } from '../../lib/domain/shareText';
  import { copyText } from '../../lib/clipboard';
  import ListHeader from './ListHeader.svelte';

  let { list, onrename, ondelete }: { list: ListRow; onrename: () => void; ondelete: () => void } = $props();

  // Edits are last-writer-wins on the whole text: save about a second after typing stops and
  // when leaving. While nothing is being typed, changes from others show up.
  let text = $state(list.body ?? '');
  let dirty = $state(false);
  let timer: ReturnType<typeof setTimeout> | undefined;

  $effect(() => {
    const remote = list.body ?? '';
    if (!dirty) text = remote;
  });

  function save() {
    clearTimeout(timer);
    if (!dirty) return;
    app.repo.setNoteBody(list.id, text);
    dirty = false;
  }

  function oninput() {
    dirty = true;
    clearTimeout(timer);
    timer = setTimeout(save, 1000);
  }

  $effect(() => () => save());
</script>

<div class="page">
  <ListHeader title={list.name} oncopy={() => copyText(noteText(list.name, text))} {onrename} {ondelete}>
    <span class="muted small">{dirty ? 'Saving…' : 'Saved'}</span>
  </ListHeader>
  <textarea bind:value={text} {oninput} onblur={save} placeholder="Write something…" aria-label="Note text" maxlength="100000"></textarea>
</div>

<svelte:window onbeforeunload={save} />

<style>
  textarea {
    min-height: 65vh;
    line-height: 1.6;
    padding: 1rem;
  }
</style>
