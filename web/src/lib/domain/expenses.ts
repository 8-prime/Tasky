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

const byId = (a: string, b: string) => (a < b ? -1 : a > b ? 1 : 0);
const gcd = (a: bigint, b: bigint): bigint => (b === 0n ? a : gcd(b, a % b));
/** Rounds towards minus infinity ([d] > 0); BigInt division truncates towards zero. */
const floorDiv = (n: bigint, d: bigint) => (n % d !== 0n && n < 0n ? n / d - 1n : n / d);

/**
 * The share rule of docs/API.md ("Expenses") and docs/fixtures/expense-line-split.json: every
 * line is shared by its own members and the [remainder] by [splitAmong]; each member's exact
 * share is rounded once for the whole expense, the leftover cents going to the largest
 * fractions (ties by ascending id). The shares add up to the amount and each is within a cent of
 * exact. Everyone named in [splitAmong] or a line is included, even with 0, in ascending id
 * order. Without lines this is the plain equal split.
 */
export function splitShares(amountMinor: number, splitAmong: readonly string[], lines: readonly LineAmount[] = []): Map<string, number> {
  const groups: Array<[number, string[]]> = lines.map((l) => [l.amount_minor, [...new Set(l.split_among)]]);
  const rest = remainder(amountMinor, lines);
  if (rest !== 0) groups.push([rest, [...new Set(splitAmong)]]);
  const shared = groups.filter(([, people]) => people.length > 0);
  const members = [...new Set([...splitAmong, ...lines.flatMap((l) => l.split_among)])].sort(byId);
  // Exact shares as N / D with a common denominator. D can be huge (the lcm of up to 100 group
  // sizes), hence BigInt.
  let d = 1n;
  for (const [, people] of shared) d = (d / gcd(d, BigInt(people.length))) * BigInt(people.length);
  const n = new Map<string, bigint>(members.map((m) => [m, 0n]));
  for (const [amount, people] of shared) {
    const part = BigInt(amount) * (d / BigInt(people.length));
    for (const m of people) n.set(m, n.get(m)! + part);
  }
  const floor = new Map<string, bigint>();
  const fraction = new Map<string, bigint>();
  for (const [m, v] of n) {
    const f = floorDiv(v, d);
    floor.set(m, f);
    fraction.set(m, v - f * d);
  }
  // Cents left after rounding everyone down: one more each for the largest fractions.
  const total = shared.reduce((sum, [amount]) => sum + BigInt(amount), 0n);
  const k = Number([...floor.values()].reduce((left, f) => left - f, total));
  const up = new Set(
    [...members]
      .sort((a, b) => {
        const fa = fraction.get(a)!;
        const fb = fraction.get(b)!;
        return fa > fb ? -1 : fa < fb ? 1 : byId(a, b);
      })
      .slice(0, k),
  );
  return new Map(members.map((m) => [m, Number(floor.get(m)!) + (up.has(m) ? 1 : 0)]));
}

/** [amountMinor] split equally between [participants] by the same rule: the expense without lines. */
export function shares(amountMinor: number, participants: readonly string[]): Map<string, number> {
  return splitShares(amountMinor, participants);
}

/** Each member's share of one expense ([splitShares]). Settlements have no lines, so any are ignored. */
export function expenseShares(
  e: Pick<ExpenseRow, 'amount_minor' | 'split_among' | 'kind'>,
  lines: readonly LineAmount[] = [],
): Map<string, number> {
  return splitShares(e.amount_minor, e.split_among, e.kind === ExpenseKind.Settlement ? [] : lines);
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
