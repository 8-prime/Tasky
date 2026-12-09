import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { ExpenseKind } from '../api/tasky-api';
import {
  balances,
  expenseShares,
  formatAllMoney,
  formatMoney,
  lineChanges,
  moneyToInput,
  parseLine,
  parseMoney,
  parseSignedMoney,
  remainder,
  settleUp,
  shareOf,
  splitShares,
  shares,
  spent,
  type Transfer,
} from './expenses';
import type { ExpenseLineRow, ExpenseRow } from './rows';

let n = 0;
const e = (paidBy: string, amount: number, split: string[], o: { currency?: string; settlement?: boolean } = {}): ExpenseRow => ({
  id: `e${n++}`,
  description: 'x',
  amount_minor: amount,
  currency: o.currency ?? 'EUR',
  date: '2026-11-07',
  paid_by: paidBy,
  split_among: split,
  kind: o.settlement ? ExpenseKind.Settlement : ExpenseKind.Expense,
});
const obj = (m: Map<string, number> | undefined) => Object.fromEntries(m ?? []);

describe('Expenses', () => {
  it('splits so shares add up, leftover cents going by ascending id', () => {
    expect(obj(shares(1000, ['c', 'a', 'b']))).toEqual({ a: 334, b: 333, c: 333 });
    expect(obj(shares(1000, ['b', 'a']))).toEqual({ a: 500, b: 500 });
    expect(obj(shares(2, ['a', 'b', 'c']))).toEqual({ a: 1, b: 1, c: 0 });
    expect(obj(shares(7, ['a', 'a']))).toEqual({ a: 7 });
    expect(shares(5, []).size).toBe(0);
    // Negative: rounded down, then the leftover cents by ascending id.
    expect(obj(shares(-7, ['c', 'a', 'b']))).toEqual({ a: -2, b: -2, c: -3 });
    expect(Object.is(shares(-1, ['a', 'b']).get('a'), 0)).toBe(true);
  });

  it('rounds exactly even when the common denominator is beyond 2^53', () => {
    const ids = Array.from({ length: 100 }, (_, i) => `m${String(i).padStart(3, '0')}`);
    // Sizes 89..100: their lcm is far beyond Number.MAX_SAFE_INTEGER.
    const lines = ids.slice(0, 12).map((_, i) => ({ amount_minor: 999_999_999_999 - i, split_among: ids.slice(0, 89 + i) }));
    const amount = 12_000_000_000_000 + 1;
    const got = splitShares(amount, ids, lines);
    expect(got.size).toBe(100);
    expect([...got.values()].every(Number.isSafeInteger)).toBe(true);
    expect([...got.values()].reduce((x, y) => x + y, 0)).toBe(amount);
    // m000..m088 are in every group, so their exact shares are equal and their shares differ by at most a cent.
    const head = ids.slice(0, 89).map((m) => got.get(m)!);
    expect(Math.max(...head) - Math.min(...head)).toBe(1);
  });

  it('nets payments against shares per currency', () => {
    const b = balances([
      e('a', 9000, ['a', 'b', 'c']), // rent: a paid, everyone owes 30
      e('b', 1000, ['a', 'b']), // b paid 10 for a and b
      e('c', 500, ['b'], { currency: 'USD' }),
    ]);
    expect(obj(b.get('EUR'))).toEqual({ a: 5500, b: -2500, c: -3000 });
    expect(obj(b.get('USD'))).toEqual({ c: 500, b: -500 });
    for (const book of b.values()) expect([...book.values()].reduce((x, y) => x + y, 0)).toBe(0);
  });

  it('moves balances back with settlements', () => {
    const expenses = [e('a', 4000, ['a', 'b']), e('b', 2000, ['a'], { settlement: true })];
    expect(obj(balances(expenses).get('EUR'))).toEqual({ a: 0, b: 0 });
    expect(obj(spent(expenses))).toEqual({ EUR: 4000 });
    expect(obj(shareOf('b', expenses))).toEqual({ EUR: 2000 });
  });

  it('settles up by paying the largest creditor first and clears everything', () => {
    const t = settleUp(new Map(Object.entries({ a: 5500, b: -2500, c: -3000, d: 0 })), 'EUR');
    expect(t).toEqual<Transfer[]>([
      { from: 'c', to: 'a', amountMinor: 3000, currency: 'EUR' },
      { from: 'b', to: 'a', amountMinor: 2500, currency: 'EUR' },
    ]);
    const chain = new Map(Object.entries({ a: 700, b: 300, c: -600, d: -400 }));
    const result = new Map(chain);
    for (const x of settleUp(chain, 'EUR')) {
      result.set(x.from, result.get(x.from)! + x.amountMinor);
      result.set(x.to, result.get(x.to)! - x.amountMinor);
    }
    expect([...result.values()].every((v) => v === 0)).toBe(true);
    expect(settleUp(new Map([['a', 0]]), 'EUR')).toHaveLength(0);
  });

  it('parses typed amounts', () => {
    expect(parseMoney('12,50', 'EUR')).toBe(1250);
    expect(parseMoney('12.5', 'EUR')).toBe(1250);
    expect(parseMoney(' 7 ', 'EUR')).toBe(700);
    expect(parseMoney(',5', 'EUR')).toBe(50);
    expect(parseMoney('12.00', 'EUR')).toBe(1200);
    expect(parseMoney('1500', 'JPY')).toBe(1500);
    for (const bad of [['1500.5', 'JPY'], ['1.234,56', 'EUR'], ['12.345', 'EUR'], ['0', 'EUR'], ['-3', 'EUR'], ['abc', 'EUR'], ['.', 'EUR'], ['', 'EUR']]) {
      expect(parseMoney(bad[0], bad[1]), bad[0]).toBeUndefined();
    }
  });

  it('parses signed amounts for lines', () => {
    expect(parseSignedMoney('-3,25', 'EUR')).toBe(-325);
    expect(parseSignedMoney('− 1.5', 'EUR')).toBe(-150);
    expect(parseSignedMoney('+2', 'EUR')).toBe(200);
    expect(parseSignedMoney('3.99', 'EUR')).toBe(399);
    expect(parseSignedMoney('-500', 'JPY')).toBe(-500);
    expect(parseSignedMoney('10000000000', 'EUR')).toBe(1_000_000_000_000);
    for (const bad of ['0', '-0', '-0.00', '--1', '1-', '-', '', 'abc', '1.234', '10000000000.01']) {
      expect(parseSignedMoney(bad, 'EUR'), bad).toBeUndefined();
    }
    expect(moneyToInput(-325, 'EUR', 'en-US')).toBe('-3.25');
  });

  it('formats in the given locale', () => {
    expect(formatMoney(1250, 'EUR', 'en-US')).toBe('€12.50');
    expect(formatMoney(1250, 'EUR', 'de-DE').replace(/\s/g, ' ')).toBe('12,50 €');
    expect(formatMoney(1500, 'JPY', 'en-US').replace('￥', '¥')).toBe('¥1,500');
    expect(moneyToInput(1250, 'EUR', 'de-DE')).toBe('12,50');
    expect(moneyToInput(1250, 'EUR', 'en-US')).toBe('12.50');
    expect(moneyToInput(5, 'EUR', 'en-US')).toBe('0.05');
    expect(formatAllMoney(new Map([['USD', 500], ['EUR', 1200]]), 'en-US')).toBe('€12.00 + $5.00');
  });
});

interface SplitCase {
  name: string;
  expense: { amount_minor: number; paid_by: string; split_among: string[] };
  lines: Array<{ name: string; amount_minor: number; split_among: string[] }>;
  expected_remainder: number;
  expected_shares: Record<string, number>;
  expected_balances: Record<string, number>;
}

describe('shares and balances (docs/fixtures/expense-line-split.json)', () => {
  const { cases } = JSON.parse(
    readFileSync(fileURLToPath(new URL('../../../../docs/fixtures/expense-line-split.json', import.meta.url)), 'utf8'),
  ) as { cases: SplitCase[] };
  it.each(cases.map((c) => [c.name, c] as const))('%s', (_, c) => {
    const expense: ExpenseRow = { ...e(c.expense.paid_by, c.expense.amount_minor, c.expense.split_among), id: 'x', currency: 'EUR' };
    const lines = c.lines.map((l, i): ExpenseLineRow => ({ ...l, id: `l${i}`, expense_id: 'x', position: i }));
    expect(remainder(expense.amount_minor, lines)).toBe(c.expected_remainder);
    const got = expenseShares(expense, lines);
    expect([...got.keys()]).toEqual(Object.keys(c.expected_shares));
    expect(obj(got)).toEqual(c.expected_shares);
    const book = balances([expense], (id) => (id === 'x' ? lines : [])).get('EUR');
    expect(obj(book)).toEqual(c.expected_balances);
    // Order doesn't matter.
    expect(obj(expenseShares(expense, [...lines].reverse()))).toEqual(c.expected_shares);
  });

  it('ignores lines of settlements and of other expenses', () => {
    const settlement = e('a', 500, ['b'], { settlement: true });
    expect(obj(expenseShares(settlement, [{ amount_minor: 200, split_among: ['a'] }]))).toEqual({ b: 500 });
    const plain = e('a', 1000, ['a', 'b']);
    expect(obj(balances([plain], (id) => (id === 'other' ? [{ amount_minor: 1000, split_among: ['b'] }] : [])).get('EUR'))).toEqual({ a: 500, b: -500 });
  });

  it('counts lines in your share', () => {
    const x = e('a', 4250, ['a', 'b']);
    const linesOf = (id: string) => (id === x.id ? [{ amount_minor: 399, split_among: ['b'] }] : []);
    expect(obj(shareOf('b', [x], linesOf))).toEqual({ EUR: 2324 });
    expect(obj(shareOf('b', [x]))).toEqual({ EUR: 2125 });
  });
});

describe('Itemizing', () => {
  const row = (id: string, name: string, amount: number, split: string[], position: number): ExpenseLineRow => ({
    id,
    expense_id: 'x',
    name,
    amount_minor: amount,
    split_among: split,
    position,
  });

  it('reads typed lines', () => {
    expect(parseLine({ key: 'k', name: ' Shampoo ', amount: '3,99', split: ['b', 'b'] }, 'EUR')).toEqual({ id: undefined, name: 'Shampoo', amountMinor: 399, splitAmong: ['b'] });
    expect(parseLine({ key: 'k', id: 'l', name: 'Return', amount: '-1', split: ['a'] }, 'EUR')).toMatchObject({ id: 'l', amountMinor: -100 });
    expect(parseLine({ key: 'k', name: '', amount: '1', split: ['a'] }, 'EUR')).toBeUndefined();
    expect(parseLine({ key: 'k', name: 'x', amount: '0', split: ['a'] }, 'EUR')).toBeUndefined();
    expect(parseLine({ key: 'k', name: 'x', amount: '1', split: [] }, 'EUR')).toBeUndefined();
  });

  it('sends only what changed', () => {
    const base = [row('l1', 'Milk', 100, ['a', 'b'], 0), row('l2', 'Bread', 200, ['a'], 1), row('l3', 'Soap', 300, ['b'], 2)];
    const changes = lineChanges(base, [
      { id: 'l1', name: 'Milk', amountMinor: 100, splitAmong: ['b', 'a'] },
      { id: 'l2', name: 'Bread', amountMinor: 250, splitAmong: ['b'] },
      { name: 'Deposit', amountMinor: -25, splitAmong: ['a'] },
    ]);
    expect(changes).toEqual({
      added: [{ name: 'Deposit', amount_minor: -25, split_among: ['a'], position: 2 }],
      changed: [{ id: 'l2', amount_minor: 250, split_among: ['b'] }],
      removed: ['l3'],
    });
    expect(lineChanges(base, base.map((l) => ({ id: l.id, name: l.name, amountMinor: l.amount_minor, splitAmong: l.split_among })))).toEqual({
      added: [],
      changed: [],
      removed: [],
    });
  });

  it('rewrites as few positions as the order needs', () => {
    const base = [row('l1', 'a', 1, ['a'], 0), row('l2', 'b', 1, ['a'], 1), row('l3', 'c', 1, ['a'], 5)];
    const input = (id: string) => ({ id, name: base.find((l) => l.id === id)!.name, amountMinor: 1, splitAmong: ['a'] });
    // The first line moved to the end: only it moves.
    expect(lineChanges(base, [input('l2'), input('l3'), input('l1')]).changed).toEqual([{ id: 'l1', position: 6 }]);
    // Appending keeps the others.
    expect(lineChanges(base, [...base.map((l) => input(l.id)), { name: 'd', amountMinor: 1, splitAmong: ['a'] }]).added[0].position).toBe(6);
    // The last line moved to the top: the others go after it.
    expect(lineChanges(base, [input('l3'), input('l1'), input('l2')]).changed).toEqual([
      { id: 'l1', position: 6 },
      { id: 'l2', position: 7 },
    ]);
  });
});
