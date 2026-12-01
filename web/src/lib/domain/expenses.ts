import { ExpenseKind } from '../api/tasky-api';
import type { ExpenseRow } from './rows';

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

/**
 * Parses what someone typed ("12,50", "12.5", "7") into minor units. Either `.` or `,` is the
 * decimal separator; grouping separators aren't accepted. Returns undefined for anything that
 * isn't a positive amount with at most the currency's number of decimals.
 */
export function parseMoney(input: string, currency: string): number | undefined {
  const s = input.replace(/[\s  ]/g, '');
  if (s === '' || (s.match(/[.,]/g)?.length ?? 0) > 1) return undefined;
  const normalized = s.replace(',', '.');
  if (!/^\d*\.?\d*$/.test(normalized) || !/\d/.test(normalized)) return undefined;
  const [int, frac = ''] = normalized.split('.');
  const fraction = frac.replace(/0+$/, '');
  const digits = fractionDigits(currency);
  if (fraction.length > digits) return undefined;
  const minor = Number(BigInt((int || '0') + fraction.padEnd(digits, '0')));
  return minor > 0 && Number.isSafeInteger(minor) ? minor : undefined;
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
 * Splits [amountMinor] equally between [participants]. The cents that don't divide evenly go one
 * each to the first participants by ascending id, so the shares always add up to the total.
 */
export function shares(amountMinor: number, participants: string[]): Map<string, number> {
  const people = [...new Set(participants)].sort();
  const out = new Map<string, number>();
  if (people.length === 0) return out;
  const base = Math.floor(amountMinor / people.length);
  const remainder = amountMinor % people.length;
  people.forEach((id, i) => out.set(id, base + (i < remainder ? 1 : 0)));
  return out;
}

function add(map: Map<string, number>, key: string, value: number): void {
  map.set(key, (map.get(key) ?? 0) + value);
}

/**
 * Net balance per currency and member: what they paid minus their shares. Positive means the
 * household owes them money; negative means they owe. Settlements count the same way, which
 * is what moves a balance back towards zero.
 */
export function balances(expenses: ExpenseRow[]): Map<string, Map<string, number>> {
  const out = new Map<string, Map<string, number>>();
  for (const e of expenses) {
    let book = out.get(e.currency);
    if (!book) out.set(e.currency, (book = new Map()));
    add(book, e.paid_by, e.amount_minor);
    for (const [user, share] of shares(e.amount_minor, e.split_among)) add(book, user, -share);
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
export function shareOf(user: string, expenses: ExpenseRow[]): Map<string, number> {
  const out = new Map<string, number>();
  for (const e of expenses) {
    if (isSettlement(e)) continue;
    const s = shares(e.amount_minor, e.split_among).get(user) ?? 0;
    if (!out.has(e.currency)) out.set(e.currency, 0);
    add(out, e.currency, s);
  }
  for (const [k, v] of out) if (v === 0) out.delete(k);
  return out;
}
