import { vitePreprocess } from '@sveltejs/vite-plugin-svelte';

export default {
  preprocess: vitePreprocess(),
  compilerOptions: {
    // Dialogs and editors copy their props into local form state on purpose: they're mounted
    // fresh (or keyed) for each thing they edit, and must not reset while someone is typing.
    warningFilter: (w) => w.code !== 'state_referenced_locally',
  },
};
