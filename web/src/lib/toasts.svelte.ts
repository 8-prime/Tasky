/** Short messages at the bottom of the window, rendered once by `Toasts.svelte`. */

export interface Toast {
  id: number;
  text: string;
  kind: 'info' | 'error';
  /** A button in the toast, e.g. "Undo". Running it closes the toast. */
  action?: { label: string; run: () => void };
}

/** How long an undo toast stays up. */
export const UNDO_TIMEOUT_MS = 5_000;

/** "Cleared 5 items". */
export function clearedText(count: number): string {
  return `Cleared ${count} ${count === 1 ? 'item' : 'items'}`;
}

export class Toasts {
  items = $state<Toast[]>([]);
  private nextId = 0;

  show(text: string, kind: Toast['kind'] = 'info', action?: Toast['action'], timeoutMs = kind === 'error' ? 8000 : 4000): number {
    const id = ++this.nextId;
    this.items = [...this.items, { id, text, kind, action }];
    setTimeout(() => this.dismiss(id), timeoutMs);
    return id;
  }

  /**
   * Offers to undo an edit that has already happened. Only the latest offer is shown: a newer one
   * replaces it, and the earlier edit simply stays done.
   */
  offerUndo(text: string, undo: () => void): number {
    this.items = this.items.filter((t) => !t.action);
    return this.show(text, 'info', { label: 'Undo', run: undo }, UNDO_TIMEOUT_MS);
  }

  /** Runs a toast's action (once) and closes it. */
  act(id: number) {
    const t = this.items.find((x) => x.id === id);
    this.dismiss(id);
    t?.action?.run();
  }

  dismiss(id: number) {
    this.items = this.items.filter((t) => t.id !== id);
  }
}

export const toasts = new Toasts();
