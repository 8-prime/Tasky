import { ApiError } from '../api/http';
import { ErrorCode, type ReceiptDraft, type ReceiptProviderTestResult } from '../api/tasky-api';
import { MAX_LINE_NAME, formatMoney, moneyToInput, type LineDraft } from './expenses';
import { newKey } from './recipe';

/** Receipt photos are scaled to this long edge before upload: legible, and well under the server's 4 MB. */
export const RECEIPT_MAX_EDGE = 1600;
export const RECEIPT_JPEG_QUALITY = 0.85;
export const RECEIPT_TYPE = 'image/jpeg';

/** [width]×[height] scaled down (never up) so the long edge is at most [maxEdge]. */
export function fitSize(width: number, height: number, maxEdge = RECEIPT_MAX_EDGE): { width: number; height: number } {
  const scale = Math.min(1, maxEdge / Math.max(width, height));
  return { width: Math.max(1, Math.round(width * scale)), height: Math.max(1, Math.round(height * scale)) };
}

/** The browser can't open the chosen file as an image (e.g. HEIC outside Safari). */
export class ReceiptPhotoError extends Error {
  constructor() {
    super('This photo can’t be opened in the browser. Take a new photo, or use a JPEG or PNG file.');
    this.name = 'ReceiptPhotoError';
  }
}

interface Drawable {
  width: number;
  height: number;
  close?: () => void;
}

interface Canvas {
  width: number;
  height: number;
  getContext(kind: '2d'): Pick<CanvasRenderingContext2D, 'drawImage' | 'fillRect' | 'fillStyle' | 'imageSmoothingQuality'> | null;
  toBlob(done: (blob: Blob | null) => void, type: string, quality: number): void;
}

/** What [resizeReceipt] needs from the browser; tests pass fakes. */
export interface ResizeEnv {
  decode: (file: Blob) => Promise<Drawable>;
  canvas: () => Canvas;
}

const browserEnv: ResizeEnv = {
  async decode(file) {
    try {
      return await createImageBitmap(file, { imageOrientation: 'from-image' });
    } catch {
      // Older browsers: an <img> (which also applies the photo's rotation).
      const url = URL.createObjectURL(file);
      try {
        const img = new Image();
        img.src = url;
        await img.decode();
        return Object.assign(img, { width: img.naturalWidth, height: img.naturalHeight });
      } finally {
        URL.revokeObjectURL(url);
      }
    }
  },
  canvas: () => document.createElement('canvas'),
};

/** The photo as a JPEG with a long edge of at most [RECEIPT_MAX_EDGE] pixels. */
export async function resizeReceipt(file: Blob, env: ResizeEnv = browserEnv): Promise<Blob> {
  let image: Drawable;
  try {
    image = await env.decode(file);
  } catch {
    throw new ReceiptPhotoError();
  }
  try {
    const { width, height } = fitSize(image.width, image.height);
    const canvas = env.canvas();
    canvas.width = width;
    canvas.height = height;
    const ctx = canvas.getContext('2d');
    if (!ctx) throw new ReceiptPhotoError();
    ctx.fillStyle = '#fff'; // transparent parts of a PNG would turn black in a JPEG
    ctx.fillRect(0, 0, width, height);
    ctx.imageSmoothingQuality = 'high';
    ctx.drawImage(image as CanvasImageSource, 0, 0, width, height);
    return await new Promise<Blob>((resolve, reject) =>
      canvas.toBlob((blob) => (blob ? resolve(blob) : reject(new ReceiptPhotoError())), RECEIPT_TYPE, RECEIPT_JPEG_QUALITY),
    );
  } finally {
    image.close?.();
  }
}

/** The expense dialog's fields, filled in from a scanned receipt. */
export interface ReceiptForm {
  description: string;
  amount: string;
  currency: string;
  date: string;
  lines: LineDraft[];
}

/**
 * [draft] as the expense dialog's fields: the merchant (or "Receipt") as the description, the
 * receipt's date or [today], and every line shared by [split] (the expense's people).
 */
export function receiptForm(draft: ReceiptDraft, split: readonly string[], today: string, key: () => string = newKey): ReceiptForm {
  const currency = draft.currency.trim().toUpperCase();
  return {
    description: draft.merchant?.trim().slice(0, 200) || 'Receipt',
    amount: moneyToInput(draft.total_minor, currency),
    currency,
    date: draft.date && /^\d{4}-\d{2}-\d{2}$/.test(draft.date) ? draft.date : today,
    lines: draft.lines.map((l) => ({ key: key(), name: l.name.slice(0, MAX_LINE_NAME), amount: moneyToInput(l.amount_minor, currency), split: [...split] })),
  };
}

/** The warning when the items don't add up to the total ([difference] = items − total), or undefined when they do. */
export function mismatchWarning(difference: number, currency: string): string | undefined {
  if (difference === 0) return undefined;
  const by = formatMoney(Math.abs(difference), currency);
  return `The items add up to ${by} ${difference > 0 ? 'more' : 'less'} than the total. A price may be misread, missing, or shifted to the next line: compare each line with the photo.`;
}

/** Where a receipt error happened: scanning (any member) or setting up and testing (the owner). */
export type ReceiptContext = 'scan' | 'setup';

/**
 * A readable message for the receipt errors in docs/API.md ("Receipt scanning"), or undefined
 * for anything else (use `errorMessage` then). [owner]: the user can fix the setup themselves.
 */
export function receiptErrorMessage(e: unknown, context: ReceiptContext, owner: boolean): string | undefined {
  if (e instanceof ReceiptPhotoError) return e.message;
  if (!(e instanceof ApiError)) return undefined;
  const fix = (ownerText: string, memberText: string) => (owner ? ownerText : memberText);
  const settings = context === 'setup' ? '' : fix(' Check it under Settings → Household.', ' Ask the household owner to check it in Settings.');
  switch (e.code) {
    case ErrorCode.ReceiptScanningNotConfigured:
      return `Receipt scanning isn’t set up for this household.${fix(' Set it up under Settings → Household.', ' The household owner can set it up in Settings.')}`;
    case ErrorCode.ProviderKeyInvalid:
      return context === 'setup' ? 'OpenRouter doesn’t accept this key. Check that you copied all of it.' : `The household’s OpenRouter key is invalid.${settings}`;
    case ErrorCode.ProviderCreditsExhausted:
      return `The household’s OpenRouter credits are used up.${fix(' Add credits at openrouter.ai, or raise the key’s credit limit.', ' Ask the household owner to add credits.')}`;
    case ErrorCode.ModelUnavailable:
      return context === 'setup'
        ? 'OpenRouter doesn’t offer this model (any more). Choose another one.'
        : `The selected model is no longer available.${fix(' Choose another one under Settings → Household.', ' Ask the household owner to choose another one in Settings.')}`;
    case ErrorCode.ProviderUnavailable:
      return context === 'setup' ? 'OpenRouter can’t be reached right now. Try again in a few minutes.' : 'Receipt scanning is temporarily unavailable. Try again in a few minutes.';
    case ErrorCode.ReceiptUnreadable:
      return context === 'setup'
        ? 'The model’s answer couldn’t be read as a receipt. Try again, or choose another model.'
        : 'Couldn’t read the receipt. Try a sharper photo of the whole receipt, flat and well lit.';
    case ErrorCode.Busy:
      return 'Another receipt of this household is being read. Try again when it’s done.';
    case ErrorCode.RateLimited:
      return 'This household has scanned many receipts in the last hour. Try again later.';
    case ErrorCode.PayloadTooLarge:
      return 'The photo is too large to send (at most 4 MB).';
    case ErrorCode.Validation:
      return context === 'scan' ? 'The server couldn’t open this photo. Try another one.' : undefined;
    case ErrorCode.NotFound:
      return 'Receipt scanning is turned off on this server.';
    default:
      return undefined;
  }
}

/** `≈ $0.0043 per receipt` for a model's estimated cost. */
export function formatCost(usd: number | undefined): string {
  if (usd === undefined) return 'price unknown';
  if (usd === 0) return 'free';
  return `≈ $${usd >= 0.01 ? usd.toFixed(3).replace(/0$/, '') : Number(usd.toPrecision(2))} per receipt`;
}

/** A readable name for an OpenRouter model ID: `anthropic/claude-haiku-5.5` → `Claude Haiku 5.5`. */
export function modelLabel(id: string): string {
  const name = id.slice(id.indexOf('/') + 1).replace(/:.*$/, '');
  return name
    .split(/[-_]/)
    .filter(Boolean)
    .map((w) => w[0].toUpperCase() + w.slice(1))
    .join(' ');
}

/** The result of `POST …/receipt-provider/test`. */
export function testResultText(r: ReceiptProviderTestResult): string {
  const seconds = `${r.seconds.toFixed(1)} s`;
  if (r.ok) return `It works: the sample receipt was read correctly (${r.lines_matched} of ${r.lines_expected} lines) in ${seconds}.`;
  return `The sample receipt was read with mistakes: ${r.lines_matched} of ${r.lines_expected} lines right, in ${seconds}. Scans will need more checking; consider another model.`;
}
