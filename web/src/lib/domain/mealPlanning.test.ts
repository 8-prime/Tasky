import { describe, expect, it } from 'vitest';
import { MealSlot } from '../api/tasky-api';
import { contributionId } from '../sync/uuids';
import { addDays, weekDays, weekStart, weekday } from './dates';
import { propose, proposeForMeal, servings } from './mealPlanning';
import type { ItemRow, MealIngredientRow, MealRow, PlanEntryRow } from './rows';

describe('MealPlanning', () => {
  it('starts weeks on Monday', () => {
    expect(weekStart('2026-11-07')).toBe('2026-11-02'); // Saturday
    expect(weekStart('2026-11-02')).toBe('2026-11-02'); // Monday
    expect(weekStart('2026-11-08')).toBe('2026-11-02'); // Sunday
    expect(weekDays('2026-11-02')).toHaveLength(7);
    expect(weekday('2026-11-08')).toBe(6);
    expect(addDays('2026-03-28', 2)).toBe('2026-03-30'); // across a DST change
    expect(addDays('2026-12-31', 1)).toBe('2027-01-01');
  });

  const entry = (id: string, owner: string | undefined, n: number | undefined, meal: string | null = 'm'): PlanEntryRow => ({
    id,
    date: '2026-11-03',
    slot: MealSlot.Dinner,
    owner_user_id: owner,
    meal_id: meal ?? undefined,
    servings: n,
  });

  it('works out default servings', () => {
    expect(servings(entry('e', undefined, undefined), 3)).toBe(3);
    expect(servings(entry('e', 'u1', undefined), 3)).toBe(1);
    expect(servings(entry('e', 'u1', 5), 3)).toBe(5);
    expect(servings(entry('e', undefined, undefined), 0)).toBe(1);
  });

  it('scales proposals and uses deterministic ids', () => {
    const meals = new Map<string, MealRow>([['m', { id: 'm', name: 'Pasta', default_servings: 2 }]]);
    const ingredients = new Map<string, MealIngredientRow[]>([
      [
        'm',
        [
          { id: 'i1', meal_id: 'm', item_id: 'pasta', amount: 250, unit: 'g' },
          { id: 'i2', meal_id: 'm', item_id: 'tom', amount: 1, note: 'ripe' },
          { id: 'i3', meal_id: 'm', item_id: 'salt' },
          { id: 'i4', meal_id: 'm', item_id: 'unknown', amount: 1, unit: 'g' },
        ],
      ],
    ]);
    const items = new Map<string, ItemRow>(
      [
        { id: 'pasta', name: 'Pasta', default_unit: 'g' },
        { id: 'tom', name: 'Tomato sauce', default_unit: 'can' },
        { id: 'salt', name: 'Salt' },
      ].map((i) => [i.id, i]),
    );
    const p = propose([entry('e1', undefined, undefined), entry('e2', 'u', 1), entry('e3', undefined, 2, null)], meals, ingredients, items, 3);
    expect(p).toHaveLength(6);
    const pasta1 = p.find((x) => x.planEntryId === 'e1' && x.itemId === 'pasta')!;
    expect(pasta1.amount).toBeCloseTo(375); // 250 * 3 / 2
    expect(pasta1.id).toBe(contributionId('e1', 'i1'));
    const sauce1 = p.find((x) => x.planEntryId === 'e1' && x.itemId === 'tom')!;
    expect(sauce1.unit).toBe('can'); // falls back to the item's default unit
    expect(sauce1.amount).toBeCloseTo(1.5);
    expect(sauce1.note).toBe('ripe');
    expect(p.find((x) => x.planEntryId === 'e2' && x.itemId === 'pasta')!.amount).toBeCloseTo(125);
    expect(p.find((x) => x.itemId === 'salt')!.amount).toBeUndefined();
  });
});

describe('proposeForMeal', () => {
  it('scales a meal without a plan entry', () => {
    let n = 0;
    const meal: MealRow = { id: 'm', name: 'Soup', default_servings: 2 };
    const items = new Map<string, ItemRow>([['i', { id: 'i', name: 'Lentils', default_unit: 'g' }]]);
    const ings: MealIngredientRow[] = [
      { id: 'a', meal_id: 'm', item_id: 'i', amount: 200 },
      { id: 'b', meal_id: 'm', item_id: 'gone', amount: 1 },
    ];
    const p = proposeForMeal(meal, ings, items, 3, () => `id${++n}`);
    expect(p).toHaveLength(1);
    expect(p[0]).toMatchObject({ id: 'id1', planEntryId: '', amount: 300, unit: 'g', itemName: 'Lentils' });
  });
});
