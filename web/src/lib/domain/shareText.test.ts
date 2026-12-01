import { describe, expect, it } from 'vitest';
import { CategoryIndex } from './categories';
import type { CategoryRow, ContributionRow, ItemRow, ListEntryRow } from './rows';
import { checklistText, groceryText, noteText } from './shareText';
import { groups, lines } from './shoppingList';

describe('ShareText', () => {
  it('copies a note body as-is', () => {
    expect(noteText('Ideas', 'First line\n  indented\n\nlast\n')).toBe('Ideas\n\nFirst line\n  indented\n\nlast');
    expect(noteText('Empty', undefined)).toBe('Empty');
    expect(noteText('Empty', '  \n')).toBe('Empty');
  });

  it('lists open checklist entries, then checked ones', () => {
    const entries: ListEntryRow[] = [
      { id: '1', list_id: 'L', text: 'Call mum', checked: true, checked_by: 'u1' },
      { id: '2', list_id: 'L', text: 'Pay rent', checked: false },
      { id: '3', list_id: 'L', text: 'Water plants', checked: false },
    ];
    expect(checklistText('Todo', entries)).toBe('Todo\n\n- Pay rent\n- Water plants\n- [x] Call mum');
    expect(checklistText('Todo', [])).toBe('Todo');
  });

  it('groups a grocery list by category with amounts', () => {
    const produce: CategoryRow = { id: 'c-produce', name: 'Fruit & vegetables', key: 'produce' };
    const dairy: CategoryRow = { id: 'c-dairy', name: 'Dairy & eggs', key: 'dairy' };
    const items = new Map<string, ItemRow>(
      [
        { id: 'tom', name: 'Tomatoes', default_unit: 'g', category_id: produce.id },
        { id: 'milk', name: 'Milk', default_unit: 'l', category_id: dairy.id },
        { id: 'cheese', name: 'Cheese', category_id: dairy.id },
        { id: 'thing', name: 'Thingamajig' },
      ].map((i) => [i.id, i]),
    );
    let n = 0;
    const c = (item: string, amount: number | undefined, unit: string | undefined, purchased = false): ContributionRow => ({
      id: `c${n++}`,
      list_id: 'L',
      item_id: item,
      amount,
      unit,
      purchased,
      purchased_by: purchased ? 'u1' : undefined,
      archived: false,
    });
    const ls = lines(
      [c('tom', 500, 'g'), c('tom', 2, 'pcs'), c('milk', 1, 'l'), c('thing', undefined, undefined), c('cheese', 200, 'g', true)],
      items,
      new CategoryIndex([produce, dairy]),
    );
    expect(groceryText('Weekly', groups(ls), ls.filter((l) => l.checked), 'Other')).toBe(
      ['Weekly', '', 'Fruit & vegetables', '- Tomatoes (500 g + 2 pcs)', '', 'Dairy & eggs', '- Milk (1 l)', '', 'Other', '- Thingamajig', '', '- [x] Cheese'].join('\n'),
    );
    expect(groceryText('Weekly', [], [], 'Other')).toBe('Weekly');
  });
});
