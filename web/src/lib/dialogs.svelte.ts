/** Promise-based confirm and text prompts, rendered once by `GlobalDialogs`. */

export interface ConfirmRequest {
  kind: 'confirm';
  title: string;
  text?: string;
  confirm: string;
  danger: boolean;
  resolve: (ok: boolean) => void;
}

export interface PromptRequest {
  kind: 'prompt';
  title: string;
  label: string;
  initial: string;
  confirm: string;
  help?: string;
  maxLength?: number;
  resolve: (value: string | undefined) => void;
}

class Dialogs {
  current = $state<ConfirmRequest | PromptRequest | undefined>(undefined);

  confirm(o: { title: string; text?: string; confirm?: string; danger?: boolean }): Promise<boolean> {
    return new Promise((resolve) => {
      this.current = { kind: 'confirm', confirm: 'Delete', danger: true, ...o, resolve };
    });
  }

  prompt(o: { title: string; label: string; initial?: string; confirm?: string; help?: string; maxLength?: number }): Promise<string | undefined> {
    return new Promise((resolve) => {
      this.current = { kind: 'prompt', initial: '', confirm: 'Save', ...o, resolve };
    });
  }

  close(result: boolean | string | undefined) {
    const c = this.current;
    this.current = undefined;
    if (c?.kind === 'confirm') c.resolve(result === true);
    else if (c?.kind === 'prompt') c.resolve(typeof result === 'string' ? result : undefined);
  }
}

export const dialogs = new Dialogs();
