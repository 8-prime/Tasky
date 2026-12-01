import { describe, expect, it } from 'vitest';
import { ExpenseKind } from '../api/tasky-api';
import {
  balances,
  formatAllMoney,
  formatMoney,
  moneyToInput,
  parseMoney,
  settleUp,
  shareOf,
  shares,
  spent,
  type Transfer,
} from './expenses';
import type { ExpenseRow } from './rows';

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
