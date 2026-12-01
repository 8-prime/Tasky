import { describe, expect, it } from 'vitest';
import { Diet, EntityKind, ExpenseKind, ListKind, RecipeDifficulty, type EntityData, type Op, type OpAction } from '../api/tasky-api';
import { Hlc } from './hlc';
import { applyOp, materialize, normalizeName, remapItem } from './opApplier';

let t = 0;
const op = (id: string, action: OpAction): Op => ({ entity_id: id, hlc: Hlc.format(1000, t++, 'n'), action });
const milk: EntityData = { type: 'item', value: { name: 'Milk', category: 'Dairy', default_unit: 'l' } };
const contribution = (purchased = false, item = 'I'): EntityData => ({
  type: 'contribution',
  value: { list_id: 'L', item_id: item, amount: 1, unit: 'l', purchased, archived: false },
});

describe('OpApplier', () => {
  it('creates, sets and deletes', () => {
    const ops = [
      op('i', { type: 'create', value: milk }),
      op('i', { type: 'set_item', value: { type: 'category', value: undefined } }),
      op('i', { type: 'set_item', value: { type: 'name', value: 'Oat milk' } }),
    ];
    expect(materialize(undefined, ops, 'me')).toEqual({ type: 'item', value: { name: 'Oat milk', category: undefined, default_unit: 'l' } });
    expect(materialize(milk, [op('i', { type: 'delete', value: EntityKind.Item })], 'me')).toBeUndefined();
  });

  it('applies expense fields', () => {
    const rent = {
      description: 'Rent',
      amount_minor: 100_000,
      currency: 'EUR',
      date: '2026-11-01',
      paid_by: 'a',
      split_among: ['a', 'b'],
      kind: ExpenseKind.Expense,
    };
    const ops = [
      op('e', { type: 'create', value: { type: 'expense', value: rent } }),
      op('e', { type: 'set_expense', value: { type: 'amount_minor', value: 120_000 } }),
      op('e', { type: 'set_expense', value: { type: 'split_among', value: ['b'] } }),
      op('e', { type: 'set_expense', value: { type: 'category', value: 'Home' } }),
      op('e', { type: 'set_expense', value: { type: 'paid_by', value: 'b' } }),
    ];
    expect(materialize(undefined, ops, 'me')).toEqual({
      type: 'expense',
      value: { ...rent, amount_minor: 120_000, split_among: ['b'], category: 'Home', paid_by: 'b' },
    });
  });

  it('ignores a set op on a missing entity', () => {
    expect(applyOp(undefined, { type: 'set_item', value: { type: 'name', value: 'x' } }, 'me')).toBeUndefined();
  });

  it('ignores a kind mismatch', () => {
    expect(applyOp(milk, { type: 'set_contribution', value: { type: 'purchased', value: true } }, 'me')).toBe(milk);
  });

  it('keeps purchased_by in step with purchased', () => {
    const checked = applyOp(contribution(), { type: 'set_contribution', value: { type: 'purchased', value: true } }, 'me');
    expect(checked?.type === 'contribution' && checked.value.purchased_by).toBe('me');
    const unchecked = applyOp(checked, { type: 'set_contribution', value: { type: 'purchased', value: false } }, 'me');
    expect(unchecked?.type === 'contribution' && unchecked.value.purchased_by).toBeUndefined();
    const created = applyOp(undefined, { type: 'create', value: contribution(true) }, 'me');
    expect(created?.type === 'contribution' && created.value.purchased_by).toBe('me');
  });

  it('applies recipe fields and keeps them through other edits', () => {
    const meal: EntityData = {
      type: 'meal',
      value: {
        name: 'Pizza',
        default_servings: 4,
        steps: [{ text: 'Knead', section: 'Dough' }, { text: 'Bake' }],
        prep_minutes: 30,
        tags: ['weekend'],
        course: ['Main'],
        diets: [Diet.Vegetarian],
        difficulty: RecipeDifficulty.Medium,
      },
    };
    const ops = [
      op('m', { type: 'create', value: meal }),
      op('m', { type: 'set_meal', value: { type: 'name', value: 'Pizza margherita' } }),
      op('m', { type: 'set_meal', value: { type: 'steps', value: [{ text: 'Order in' }] } }),
      op('m', { type: 'set_meal', value: { type: 'cook_minutes', value: 12 } }),
      op('m', { type: 'set_meal', value: { type: 'difficulty', value: undefined } }),
      op('m', { type: 'set_meal', value: { type: 'diets', value: [Diet.Vegan, Diet.GlutenFree] } }),
    ];
    expect(materialize(undefined, ops, 'me')).toEqual({
      type: 'meal',
      value: {
        name: 'Pizza margherita',
        default_servings: 4,
        steps: [{ text: 'Order in' }],
        prep_minutes: 30,
        cook_minutes: 12,
        tags: ['weekend'],
        course: ['Main'],
        diets: [Diet.Vegan, Diet.GlutenFree],
        difficulty: undefined,
      },
    });
    const ingredient: EntityData = { type: 'meal_ingredient', value: { meal_id: 'M', item_id: 'I', section: 'Dough' } };
    expect(applyOp(ingredient, { type: 'set_meal_ingredient', value: { type: 'amount', value: 500 } }, 'me')).toEqual({
      type: 'meal_ingredient',
      value: { meal_id: 'M', item_id: 'I', amount: 500, section: 'Dough' },
    });
  });

  it('rewrites item references when items are merged', () => {
    const createContribution = remapItem(op('c', { type: 'create', value: contribution() }), 'I', 'T');
    expect(createContribution.action).toEqual({ type: 'create', value: contribution(false, 'T') });

    const ingredient: EntityData = { type: 'meal_ingredient', value: { meal_id: 'M', item_id: 'I' } };
    const createIngredient = remapItem(op('m', { type: 'create', value: ingredient }), 'I', 'T');
    expect(createIngredient.action).toEqual({ type: 'create', value: { type: 'meal_ingredient', value: { meal_id: 'M', item_id: 'T' } } });

    const setIngredient = remapItem(op('m', { type: 'set_meal_ingredient', value: { type: 'item_id', value: 'I' } }), 'I', 'T');
    expect(setIngredient.action).toEqual({ type: 'set_meal_ingredient', value: { type: 'item_id', value: 'T' } });

    expect(remapItem(op('I', { type: 'set_item', value: { type: 'category', value: 'Dairy' } }), 'I', 'T').entity_id).toBe('T');

    const unrelated = op('x', { type: 'set_item', value: { type: 'category', value: 'Dairy' } });
    expect(remapItem(unrelated, 'I', 'T')).toBe(unrelated);
  });

  it('normalizes names like the server', () => {
    expect(normalizeName('  Cherry \t  Tomatoes ')).toBe('cherry tomatoes');
    expect(normalizeName('MILK')).toBe('milk');
  });

  it('handles checklist entries and note bodies', () => {
    const entry: EntityData = { type: 'list_entry', value: { list_id: 'l', text: 'Call plumber', checked: true, checked_by: 'someone-else' } };
    // Creating attributes a pre-checked entry to me, like the server does.
    const created = applyOp(undefined, { type: 'create', value: entry }, 'me');
    expect(created?.type === 'list_entry' && created.value.checked_by).toBe('me');
    const unchecked = applyOp(created, { type: 'set_list_entry', value: { type: 'checked', value: false } }, 'me');
    expect(unchecked?.type === 'list_entry' && [unchecked.value.checked, unchecked.value.checked_by]).toEqual([false, undefined]);

    const note: EntityData = { type: 'list', value: { name: 'Ideas', kind: ListKind.Note } };
    const edited = applyOp(note, { type: 'set_list', value: { type: 'body', value: 'hi' } }, 'me');
    expect(edited).toEqual({ type: 'list', value: { name: 'Ideas', kind: ListKind.Note, body: 'hi' } });
  });
});
