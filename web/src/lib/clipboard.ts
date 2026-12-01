import { app } from './app.svelte';

/** Copies text and says so; falls back to a hidden textarea where the async API isn't available (plain http). */
export async function copyText(text: string, what = 'Copied to the clipboard') {
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(text);
    } else {
      const ta = document.createElement('textarea');
      ta.value = text;
      ta.style.position = 'fixed';
      ta.style.opacity = '0';
      document.body.append(ta);
      ta.select();
      document.execCommand('copy');
      ta.remove();
    }
    app.toast(what);
  } catch {
    app.toast('Couldn’t copy to the clipboard.', 'error');
  }
}
