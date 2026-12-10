import { describe, expect, it } from 'vitest';
import { ApiError } from '../api/http';
import { ErrorCode, type ReceiptDraft } from '../api/tasky-api';
import { parseSignedMoney } from './expenses';
import {
  ReceiptPhotoError,
  fitSize,
  formatCost,
  mismatchWarning,
  modelLabel,
  receiptErrorMessage,
  receiptForm,
  resizeReceipt,
  testResultText,
  type ResizeEnv,
} from './receipts';

describe('fitSize', () => {
  it('scales the long edge down to 1600 px', () => {
    expect(fitSize(4000, 3000)).toEqual({ width: 1600, height: 1200 });
    expect(fitSize(1200, 3000)).toEqual({ width: 640, height: 1600 });
    expect(fitSize(3024, 4032)).toEqual({ width: 1200, height: 1600 });
  });

  it('never scales up', () => {
    expect(fitSize(800, 1200)).toEqual({ width: 800, height: 1200 });
    expect(fitSize(1600, 900)).toEqual({ width: 1600, height: 900 });
  });
});

describe('resizeReceipt', () => {
  function fakeEnv(image: { width: number; height: number } | Error) {
    const seen = { canvas: { width: 0, height: 0 }, drawn: [] as number[], type: '', quality: 0, closed: false };
    const env: ResizeEnv = {
      decode: async () => {
        if (image instanceof Error) throw image;
        return { ...image, close: () => (seen.closed = true) };
      },
      canvas: () => {
        const canvas = {
          width: 0,
          height: 0,
          getContext: () => ({
            fillStyle: '',
            imageSmoothingQuality: 'low' as ImageSmoothingQuality,
            fillRect: () => {},
            drawImage: (_img: unknown, ...args: number[]) => void seen.drawn.push(...args),
          }),
          toBlob: (done: (b: Blob | null) => void, type: string, quality: number) => {
            seen.canvas = { width: canvas.width, height: canvas.height };
            seen.type = type;
            seen.quality = quality;
            done(new Blob(['jpeg'], { type }));
          },
        };
        return canvas as unknown as ReturnType<ResizeEnv['canvas']>;
      },
    };
    return { env, seen };
  }

  it('draws the photo at 1600 px on the long edge as a JPEG of quality 0.85', async () => {
    const { env, seen } = fakeEnv({ width: 3000, height: 4000 });
    const blob = await resizeReceipt(new Blob(['raw']), env);
    expect(blob.type).toBe('image/jpeg');
    expect(seen.canvas).toEqual({ width: 1200, height: 1600 });
    expect(seen.drawn).toEqual([0, 0, 1200, 1600]);
    expect(seen.type).toBe('image/jpeg');
    expect(seen.quality).toBe(0.85);
    expect(seen.closed).toBe(true);
  });

  it('reports a file the browser can’t open', async () => {
    const { env } = fakeEnv(new Error('decode'));
    await expect(resizeReceipt(new Blob(['heic']), env)).rejects.toBeInstanceOf(ReceiptPhotoError);
  });
});

describe('receiptForm', () => {
  const draft: ReceiptDraft = {
    merchant: 'REWE',
    date: '2026-11-28',
    currency: 'EUR',
    total_minor: 9865,
    lines: [
      { name: 'STEAKHUEFTE', amount_minor: 1016 },
      { name: 'LEERGUT EINWEG', amount_minor: -125 },
    ],
  };
  let n = 0;
  const key = () => `k${++n}`;

  it('fills in the dialog from the draft, every line shared by the expense’s people', () => {
    const f = receiptForm(draft, ['alex', 'sam'], '2026-12-09', key);
    expect(f.description).toBe('REWE');
    expect(f.currency).toBe('EUR');
    expect(f.date).toBe('2026-11-28');
    expect(parseSignedMoney(f.amount, 'EUR')).toBe(9865);
    expect(f.lines.map((l) => [l.name, parseSignedMoney(l.amount, 'EUR'), l.split])).toEqual([
      ['STEAKHUEFTE', 1016, ['alex', 'sam']],
      ['LEERGUT EINWEG', -125, ['alex', 'sam']],
    ]);
    expect(new Set(f.lines.map((l) => l.key)).size).toBe(2);
    // Each line has its own list to edit.
    expect(f.lines[0].split).not.toBe(f.lines[1].split);
  });

  it('uses "Receipt" and today when the receipt shows no merchant or date', () => {
    const f = receiptForm({ ...draft, merchant: '  ', date: undefined }, ['alex'], '2026-12-09', key);
    expect(f.description).toBe('Receipt');
    expect(f.date).toBe('2026-12-09');
  });

  it('keeps the receipt’s currency and its digits', () => {
    const f = receiptForm({ ...draft, currency: 'jpy', total_minor: 1980, lines: [{ name: 'ONIGIRI', amount_minor: 180 }] }, ['alex'], '2026-12-09', key);
    expect(f.currency).toBe('JPY');
    expect(f.amount).toBe('1980');
    expect(f.lines[0].amount).toBe('180');
  });
});

describe('mismatchWarning', () => {
  it('says by how much the items miss the total', () => {
    expect(mismatchWarning(0, 'EUR')).toBeUndefined();
    expect(mismatchWarning(250, 'EUR')).toMatch(/2\.50 more than the total/);
    expect(mismatchWarning(-99, 'EUR')).toMatch(/0\.99 less than the total.*compare each line with the photo/);
  });
});

describe('receiptErrorMessage', () => {
  const err = (status: number, code: ErrorCode) => new ApiError(status, code, 'server text');

  it('has the messages of docs/API.md for scanning', () => {
    const scan = (status: number, code: ErrorCode) => receiptErrorMessage(err(status, code), 'scan', false);
    expect(scan(409, ErrorCode.ReceiptScanningNotConfigured)).toMatch(/isn’t set up.*household owner/);
    expect(scan(422, ErrorCode.ProviderKeyInvalid)).toMatch(/^The household’s OpenRouter key is invalid\. Ask the household owner/);
    expect(scan(422, ErrorCode.ProviderCreditsExhausted)).toMatch(/^The household’s OpenRouter credits are used up\./);
    expect(scan(422, ErrorCode.ModelUnavailable)).toMatch(/^The selected model is no longer available\./);
    expect(scan(503, ErrorCode.ProviderUnavailable)).toMatch(/^Receipt scanning is temporarily unavailable\./);
    expect(scan(422, ErrorCode.ReceiptUnreadable)).toMatch(/^Couldn’t read the receipt\./);
    expect(scan(409, ErrorCode.Busy)).toMatch(/being read/);
    expect(scan(429, ErrorCode.RateLimited)).toMatch(/last hour/);
    expect(scan(413, ErrorCode.PayloadTooLarge)).toMatch(/too large/);
    expect(scan(400, ErrorCode.Validation)).toMatch(/couldn’t open this photo/);
    expect(scan(404, ErrorCode.NotFound)).toMatch(/turned off on this server/);
  });

  it('tells the owner where to fix the setup', () => {
    expect(receiptErrorMessage(err(422, ErrorCode.ProviderKeyInvalid), 'scan', true)).toMatch(/Settings → Household/);
    expect(receiptErrorMessage(err(409, ErrorCode.ReceiptScanningNotConfigured), 'scan', true)).toMatch(/Set it up under Settings/);
  });

  it('speaks of the entered key and model while setting up', () => {
    expect(receiptErrorMessage(err(422, ErrorCode.ProviderKeyInvalid), 'setup', true)).toMatch(/doesn’t accept this key/);
    expect(receiptErrorMessage(err(422, ErrorCode.ModelUnavailable), 'setup', true)).toMatch(/Choose another one/);
    // The server's own explanation (e.g. a model that can't read images) is better here.
    expect(receiptErrorMessage(err(400, ErrorCode.Validation), 'setup', true)).toBeUndefined();
  });

  it('leaves other errors to errorMessage', () => {
    expect(receiptErrorMessage(err(403, ErrorCode.Forbidden), 'scan', false)).toBeUndefined();
    expect(receiptErrorMessage(new ApiError(0, undefined, 'offline'), 'scan', false)).toBeUndefined();
    expect(receiptErrorMessage(new Error('x'), 'scan', false)).toBeUndefined();
    expect(receiptErrorMessage(new ReceiptPhotoError(), 'scan', false)).toMatch(/can’t be opened/);
  });
});

describe('models', () => {
  it('formats the cost per receipt', () => {
    expect(formatCost(0.0043)).toBe('≈ $0.0043 per receipt');
    expect(formatCost(0.000123)).toBe('≈ $0.00012 per receipt');
    expect(formatCost(0.05)).toBe('≈ $0.05 per receipt');
    expect(formatCost(0.012)).toBe('≈ $0.012 per receipt');
    expect(formatCost(undefined)).toBe('price unknown');
  });

  it('names a model from its ID', () => {
    expect(modelLabel('anthropic/claude-haiku-5.5')).toBe('Claude Haiku 5.5');
    expect(modelLabel('google/gemini-3.5-flash-lite')).toBe('Gemini 3.5 Flash Lite');
    expect(modelLabel('plain')).toBe('Plain');
  });

  it('describes a test', () => {
    expect(testResultText({ ok: true, lines_matched: 44, lines_expected: 44, seconds: 8.14 })).toBe(
      'It works: the sample receipt was read correctly (44 of 44 lines) in 8.1 s.',
    );
    expect(testResultText({ ok: false, lines_matched: 40, lines_expected: 44, seconds: 12 })).toMatch(/40 of 44 lines right, in 12\.0 s/);
  });
});
