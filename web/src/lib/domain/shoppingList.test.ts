import { describe, expect, it } from 'vitest';
import { CategoryIndex } from './categories';
import type { CategoryRow, ContributionRow, ItemRow, StoreRow } from './rows';
import { groups, lines, openIds, purchasedIds } from './shoppingList';
import { format, formatAmount, number, parseAmount, sum } from './units';

const produce: CategoryRow = { id: 'c-produce', name: 'Fruit & vegetables', key: 'produce' };
const dairy: CategoryRow = { id: 'c-dairy', name: 'Dairy & eggs', key: 'dairy' };
const canned: CategoryRow = { id: 'c-canned', name: 'Canned & jarred', key: 'canned' };
const spices: CategoryRow = { id: 'c-condiments', name: 'Oils, spices & sauces', key: 'condiments' };
const pantry: CategoryRow = { id: 'c-pantry', name: 'Pantry' };
const categories = new CategoryIndex([spices, dairy, produce, canned, pantry]);

const items = new Map<string, ItemRow>(
  [
    { id: 'tom', name: 'Tomatoes', default_unit: 'g' },
    { id: 'milk', name: 'Milk', default_unit: 'l' },
    { id: 'apple', name: 'apples' },
    // Picked by hand: wins over the automatic "condiments".
    { id: 'salt', name: 'Salt', category_id: pantry.id },
    { id: 'beans', name: 'Beans' },
    { id: 'thing', name: 'Thingamajig' },
    // Its category was deleted: back to automatic.
    { id: 'pepper', name: 'Pepper', category_id: 'deleted' },
  ].map((i) => [i.id, i]),
);

let n = 0;
function c(item: string, amount: number | undefined, unit: string | undefined, o: { purchased?: boolean; archived?: boolean; by?: string } = {}): ContributionRow {
  return {
    id: `c${n++}`,
    list_id: 'L',
    item_id: item,
    amount,
    unit,
    purchased: !!o.purchased,
    purchased_by: o.purchased ? (o.by ?? 'u1') : undefined,
    archived: !!o.archived,
  };
}

describe('Units', () => {
  it('sums across units within a dimension', () => {
    const q = sum([[500, 'g'], [0.7, 'kg'], [2, 'pcs'], [1, 'can'], [1, 'Can'], [undefined, 'g']]);
    expect(format(q)).toBe('1.2 kg + 2 pcs + 1 can + 1 Can');
    expect(format(sum([[500, 'g'], [250, 'g']]))).toBe('750 g');
    expect(format(sum([[1, 'l'], [500, 'ml']]))).toBe('1.5 l');
    expect(format(sum([[2, 'tbsp'], [1, 'tsp']]))).toBe('35 ml');
    expect(format(sum([[2, 'tbsp'], [1, 'tbsp']]))).toBe('3 tbsp');
    expect(format(sum([[2, undefined], [1, 'PCS']]))).toBe('3 pcs');
  });

  it('formats and parses numbers', () => {
    expect(number(1.25)).toBe('1.25');
    expect(number(3)).toBe('3');
    expect(number(1 / 3)).toBe('0.33');
    expect(parseAmount(' 1,5 ')).toBe(1.5);
    expect(parseAmount('abc')).toBeUndefined();
    expect(parseAmount('-1')).toBeUndefined();
    expect(parseAmount('')).toBeUndefined();
    expect(formatAmount(200, ' g ')).toBe('200 g');
    expect(formatAmount(undefined, 'pinch')).toBe('pinch');
    expect(formatAmount(2, undefined)).toBe('2');
  });
});

describe('ShoppingList', () => {
  it('builds lines with open amounts and check state', () => {
    const ls = lines(
      [
        c('tom', 500, 'g'),
        c('tom', 2, 'pcs'),
        c('tom', 250, 'g', { purchased: true }),
        c('milk', 1, 'l', { purchased: true, by: 'anna' }),
        c('milk', 2, 'l', { archived: true }),
        c('salt', undefined, undefined),
        c('ghost', 1, 'g'), // item not known locally: skipped
      ],
      items,
      categories,
    );
    expect(ls.map((l) => l.name)).toEqual(['Tomatoes', 'Salt', 'Milk']);
    const [tom, salt, milk] = ls;
    expect(format(tom.open)).toBe('500 g + 2 pcs');
    expect(tom.checked).toBe(false);
    expect(openIds(tom)).toHaveLength(2);
    expect(purchasedIds(tom)).toHaveLength(1);
    expect(salt.open).toHaveLength(0);
    expect(salt.checked).toBe(false);
    expect(milk.checked).toBe(true);
    expect(milk.checkedBy).toEqual(['anna']);
    expect(milk.contributions).toHaveLength(1); // the archived one is gone
  });

  const all = () => [
    c('salt', 1, 'g'),
    c('tom', 1, 'g'),
    c('apple', 1, undefined),
    c('beans', 1, 'can'),
    c('thing', 1, undefined),
    c('pepper', 1, undefined),
    c('milk', 1, 'l', { purchased: true }),
  ];

  it('groups by category in the default order with checked last', () => {
    const ls = lines(all(), items, categories);
    // Produce (apples before Tomatoes ignoring case), canned, condiments, the household's own
    // categories, "Other", then checked.
    expect(ls.map((l) => l.name)).toEqual(['apples', 'Tomatoes', 'Beans', 'Pepper', 'Salt', 'Thingamajig', 'Milk']);
    expect(groups(ls).map((g) => g.category)).toEqual([produce, canned, spices, pantry, undefined]);
    const byName = new Map(ls.map((l) => [l.name, l]));
    expect(byName.get('Salt')!.automaticCategory).toBe(false);
    expect(byName.get('Pepper')!.automaticCategory).toBe(true);
    expect(byName.get('Milk')!.category).toEqual(dairy);
  });

  it('follows the store layout', () => {
    // The layout lists pantry and canned first (and a deleted category); the rest follow in default order.
    const store: StoreRow = { id: 's', name: 'Corner shop', category_order: [pantry.id, 'deleted', canned.id] };
    const ls = lines(all(), items, categories, store);
    expect(ls.map((l) => l.name)).toEqual(['Salt', 'Beans', 'apples', 'Tomatoes', 'Pepper', 'Thingamajig', 'Milk']);
    expect(groups(ls).map((g) => g.category)).toEqual([pantry, canned, produce, spices, undefined]);
  });

  it('shows a line again with only the new amount', () => {
    // Someone checked the line while another person added more.
    const ls = lines([c('tom', 500, 'g', { purchased: true }), c('tom', 200, 'g')], items);
    expect(ls[0].checked).toBe(false);
    expect(format(ls[0].open)).toBe('200 g');
  });
});
