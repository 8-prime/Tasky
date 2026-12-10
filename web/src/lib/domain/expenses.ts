import { ExpenseKind } from '../api/tasky-api';
import type { ExpenseLineRow, ExpenseRow } from './rows';

/** Amounts are whole minor units (cents) of an ISO 4217 currency, never floating point. */
export const FALLBACK_CURRENCY = 'EUR';

export function isValidCurrency(code: string): boolean {
  return /^[A-Z]{3}$/.test(code);
}

export function fractionDigits(currency: string): number {
  try {
    const d = new Intl.NumberFormat('en', { style: 'currency', currency }).resolvedOptions().maximumFractionDigits;
    return d != null && d >= 0 ? d : 2;
  } catch {
    return 2;
  }
}

/** The currency of the browser's region, used until the household has expenses. */
export function localCurrency(locale: string = navigator.language): string {
  const region = (() => {
    try {
      return new Intl.Locale(locale).maximize().region;
    } catch {
      return undefined;
    }
  })();
  return (region && REGION_CURRENCY[region]) || FALLBACK_CURRENCY;
}

const EURO = ['AT', 'BE', 'CY', 'DE', 'EE', 'ES', 'FI', 'FR', 'GR', 'HR', 'IE', 'IT', 'LT', 'LU', 'LV', 'MT', 'NL', 'PT', 'SI', 'SK'];
const REGION_CURRENCY: Record<string, string> = {
  ...Object.fromEntries(EURO.map((r) => [r, 'EUR'])),
  US: 'USD', GB: 'GBP', CH: 'CHF', CA: 'CAD', AU: 'AUD', NZ: 'NZD', JP: 'JPY', CN: 'CNY', IN: 'INR', SE: 'SEK',
  NO: 'NOK', DK: 'DKK', PL: 'PLN', CZ: 'CZK', HU: 'HUF', BR: 'BRL', MX: 'MXN', ZA: 'ZAR', KR: 'KRW', TR: 'TRY',
};

/** The largest amount the server accepts, in minor units (either way for expense lines). */
export const MAX_AMOUNT_MINOR = 1_000_000_000_000;

/** Unsigned [input] in minor units, or undefined if it isn't a plain number with at most the currency's decimals. */
function parseUnsigned(s: string, currency: string): number | undefined {
  if (s === '' || (s.match(/[.,]/g)?.length ?? 0) > 1) return undefined;
  const normalized = s.replace(',', '.');
  if (!/^\d*\.?\d*$/.test(normalized) || !/\d/.test(normalized)) return undefined;
  const [int, frac = ''] = normalized.split('.');
  const fraction = frac.replace(/0+$/, '');
  const digits = fractionDigits(currency);
  if (fraction.length > digits) return undefined;
  const minor = Number(BigInt((int || '0') + fraction.padEnd(digits, '0')));
  return Number.isSafeInteger(minor) ? minor : undefined;
}

const blanks = (input: string) => input.replace(/[\s\u00a0\u202f]/g, '');

/**
 * Parses what someone typed ("12,50", "12.5", "7") into minor units. Either `.` or `,` is the
 * decimal separator; grouping separators aren't accepted. Returns undefined for anything that
 * isn't a positive amount with at most the currency's number of decimals.
 */
export function parseMoney(input: string, currency: string): number | undefined {
  const minor = parseUnsigned(blanks(input), currency);
  return minor !== undefined && minor > 0 ? minor : undefined;
}

/**
 * Like [parseMoney], for amounts that may be negative (an expense line for a return or a
 * discount): a leading `-` or `−` negates. Returns undefined for zero and for anything beyond
 * [MAX_AMOUNT_MINOR] either way.
 */
export function parseSignedMoney(input: string, currency: string): number | undefined {
  const s = blanks(input);
  const negative = /^[-−]/.test(s);
  const minor = parseUnsigned(s.replace(/^[-−+]/, ''), currency);
  if (minor === undefined || minor === 0 || minor > MAX_AMOUNT_MINOR) return undefined;
  return negative ? -minor : minor;
}

/** Minor units as editable text, e.g. `12.50`. */
export function moneyToInput(minor: number, currency: string, locale?: string): string {
  const digits = fractionDigits(currency);
  const negative = minor < 0;
  const abs = String(Math.abs(minor)).padStart(digits + 1, '0');
  const text = digits === 0 ? abs : `${abs.slice(0, -digits)}.${abs.slice(-digits)}`;
  const sep = new Intl.NumberFormat(locale).formatToParts(1.5).find((p) => p.type === 'decimal')?.value ?? '.';
  return (negative ? '-' : '') + text.replace('.', sep);
}

export function formatMoney(minor: number, currency: string, locale?: string): string {
  const digits = fractionDigits(currency);
  const value = minor / 10 ** digits;
  try {
    return new Intl.NumberFormat(locale, {
      style: 'currency',
      currency,
      minimumFractionDigits: digits,
      maximumFractionDigits: digits,
    }).format(value);
  } catch {
    return `${new Intl.NumberFormat(locale, { minimumFractionDigits: digits, maximumFractionDigits: digits }).format(value)} ${currency}`;
  }
}

/** Several currencies side by side: `€12.00 + $5.00`. */
export function formatAllMoney(byCurrency: Map<string, number>, locale?: string): string {
  return [...byCurrency.entries()]
    .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))
    .map(([c, v]) => formatMoney(v, c, locale))
    .join(' + ');
}

/** A suggested repayment: [from] pays [to] to settle up. */
export interface Transfer {
  from: string;
  to: string;
  amountMinor: number;
  currency: string;
}

export function isSettlement(e: ExpenseRow): boolean {
  return e.kind === ExpenseKind.Settlement;
}

/**
 * Splits [amountMinor] equally between [participants]: sorted by ascending id, each gets
 * `|amount| div n` and the first `|amount| mod n` one cent more; a negative amount is split the
 * same way and every share negated. The shares always add up to the amount.
 */
export function shares(amountMinor: number, participants: readonly string[]): Map<string, number> {
  const people = [...new Set(participants)].sort();
  const out = new Map<string, number>();
  if (people.length === 0) return out;
  const abs = Math.abs(amountMinor);
  const base = Math.floor(abs / people.length);
  const extra = abs % people.length;
  people.forEach((id, i) => {
    const share = base + (i < extra ? 1 : 0);
    out.set(id, amountMinor < 0 ? 0 - share : share); // `0 - x`, so a zero share isn't -0
  });
  return out;
}

function add(map: Map<string, number>, key: string, value: number): void {
  map.set(key, (map.get(key) ?? 0) + value);
}

/** What the share rules need of an expense line. */
export type LineAmount = Pick<ExpenseLineRow, 'amount_minor' | 'split_among'>;

/** The live lines of an expense (none for settlements or unknown ids). */
export type LinesOf = (expenseId: string) => readonly LineAmount[];

const noLines: LinesOf = () => [];

/** What the lines don't cover: the amount minus their sum. Zero or negative is fine. */
export function remainder(amountMinor: number, lines: readonly LineAmount[]): number {
  return lines.reduce((rest, l) => rest - l.amount_minor, amountMinor);
}

/**
 * Each member's share of one expense (docs/fixtures/expense-line-split.json): every line is
 * split among its own members, and the [remainder] among the expense's `split_among`. Everyone
 * named in the expense or a line is included, even with 0, in ascending id order. Settlements
 * have no lines, so any are ignored.
 */
export function expenseShares(
  e: Pick<ExpenseRow, 'amount_minor' | 'split_among' | 'kind'>,
  lines: readonly LineAmount[] = [],
): Map<string, number> {
  const parts = e.kind === ExpenseKind.Settlement ? [] : lines;
  const sum = new Map<string, number>();
  for (const l of parts) for (const [user, s] of shares(l.amount_minor, l.split_among)) add(sum, user, s);
  for (const [user, s] of shares(remainder(e.amount_minor, parts), e.split_among)) add(sum, user, s);
  return new Map([...sum].sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0)));
}

/**
 * Net balance per currency and member: what they paid minus their shares. Positive means the
 * household owes them money; negative means they owe. Settlements count the same way, which
 * is what moves a balance back towards zero.
 */
export function balances(expenses: ExpenseRow[], linesOf: LinesOf = noLines): Map<string, Map<string, number>> {
  const out = new Map<string, Map<string, number>>();
  for (const e of expenses) {
    let book = out.get(e.currency);
    if (!book) out.set(e.currency, (book = new Map()));
    add(book, e.paid_by, e.amount_minor);
    for (const [user, share] of expenseShares(e, linesOf(e.id))) add(book, user, 0 - share);
  }
  return out;
}

/**
 * A short list of payments that brings every balance in [book] to zero: the largest debtor
 * repeatedly pays the largest creditor. Ties are broken by id so every device suggests the same.
 */
export function settleUp(book: Map<string, number>, currency: string): Transfer[] {
  const creditors: Array<[string, number]> = [...book].filter(([, v]) => v > 0);
  const debtors: Array<[string, number]> = [...book].filter(([, v]) => v < 0).map(([k, v]) => [k, -v]);
  const order = (a: [string, number], b: [string, number]) => b[1] - a[1] || (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0);
  const transfers: Transfer[] = [];
  while (creditors.length > 0 && debtors.length > 0) {
    creditors.sort(order);
    debtors.sort(order);
    const [to, owed] = creditors[0];
    const [from, owes] = debtors[0];
    const amount = Math.min(owed, owes);
    transfers.push({ from, to, amountMinor: amount, currency });
    if (owed === amount) creditors.shift();
    else creditors[0] = [to, owed - amount];
    if (owes === amount) debtors.shift();
    else debtors[0] = [from, owes - amount];
  }
  return transfers;
}

/** What was spent, per currency. Settlements only move money around, so they don't count. */
export function spent(expenses: ExpenseRow[]): Map<string, number> {
  const out = new Map<string, number>();
  for (const e of expenses) if (!isSettlement(e)) add(out, e.currency, e.amount_minor);
  return out;
}

/** [user]'s part of what was spent, per currency (zero entries left out). */
export function shareOf(user: string, expenses: ExpenseRow[], linesOf: LinesOf = noLines): Map<string, number> {
  const out = new Map<string, number>();
  for (const e of expenses) {
    if (isSettlement(e)) continue;
    const s = expenseShares(e, linesOf(e.id)).get(user) ?? 0;
    if (!out.has(e.currency)) out.set(e.currency, 0);
    add(out, e.currency, s);
  }
  for (const [k, v] of out) if (v === 0) out.delete(k);
  return out;
}

// ---------- itemizing ----------

/** One line of the expense dialog, as typed. [id] is set for lines that already exist. */
export interface LineDraft {
  key: string;
  id?: string;
  name: string;
  amount: string;
  split: string[];
}

/** A line ready to save, in display order. */
export interface LineInput {
  id?: string;
  name: string;
  amountMinor: number;
  splitAmong: string[];
}

export const MAX_LINE_NAME = 200;

export function lineDraft(key: string, line: ExpenseLineRow, currency: string): LineDraft {
  return { key, id: line.id, name: line.name, amount: moneyToInput(line.amount_minor, currency), split: [...line.split_among] };
}

/** A line the dialog ignores: nothing typed yet. */
export const isBlankLine = (d: LineDraft) => !d.name.trim() && !d.amount.trim();

/** [d] as a line to save, or undefined if it isn't valid (see docs/API.md for the limits). */
export function parseLine(d: LineDraft, currency: string): LineInput | undefined {
  const name = d.name.trim();
  const amountMinor = parseSignedMoney(d.amount, currency);
  const splitAmong = [...new Set(d.split)];
  if (!name || name.length > MAX_LINE_NAME || amountMinor === undefined || splitAmong.length === 0 || splitAmong.length > 100) return undefined;
  return { id: d.id, name, amountMinor, splitAmong };
}

export interface LineValues {
  name: string;
  amount_minor: number;
  split_among: string[];
  position: number;
}

export interface LineChanges {
  added: LineValues[];
  /** Only the fields that differ. */
  changed: Array<{ id: string } & Partial<LineValues>>;
  removed: string[];
}

const sameMembers = (a: readonly string[], b: readonly string[]) => a.length === b.length && new Set(a).size === new Set([...a, ...b]).size;

/**
 * Line creates, per-field updates and deletes turning [base] (the lines as the dialog opened)
 * into [lines] (in display order). Positions only change where the order requires it: a line
 * keeps its position while that is above the previous line's, otherwise it goes right after it,
 * so appending or moving one line rewrites as few positions as possible.
 */
export function lineChanges(base: readonly ExpenseLineRow[], lines: readonly LineInput[]): LineChanges {
  const before = new Map(base.map((l) => [l.id, l]));
  const out: LineChanges = { added: [], changed: [], removed: [] };
  const kept = new Set<string>();
  let previous: number | undefined;
  for (const l of lines) {
    const old = l.id ? before.get(l.id) : undefined;
    const position = old && (previous === undefined || old.position > previous) ? old.position : previous === undefined ? 0 : previous + 1;
    previous = position;
    if (!old) {
      out.added.push({ name: l.name, amount_minor: l.amountMinor, split_among: l.splitAmong, position });
      continue;
    }
    kept.add(old.id);
    const c: { id: string } & Partial<LineValues> = { id: old.id };
    if (l.name !== old.name) c.name = l.name;
    if (l.amountMinor !== old.amount_minor) c.amount_minor = l.amountMinor;
    if (!sameMembers(l.splitAmong, old.split_among)) c.split_among = l.splitAmong;
    if (position !== old.position) c.position = position;
    if (Object.keys(c).length > 1) out.changed.push(c);
  }
  for (const l of base) if (!kept.has(l.id)) out.removed.push(l.id);
  return out;
}
