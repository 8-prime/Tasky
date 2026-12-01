import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { Diet, MealSlot, RecipeDifficulty } from '../api/tasky-api';
import {
  EMPTY_FILTER,
  HISTORY_WEEKS,
  activeFilterCount,
  createdAt,
  filterFromQuery,
  filterMeals,
  filterOptions,
  filterToQuery,
  fold,
  formatMinutes,
  type MealFilter,
} from './mealFilter';
import type { ItemRow, MealIngredientRow, MealRow, PlanEntryRow } from './rows';

interface Fixture {
  today: string;
  items: ItemRow[];
  meals: MealRow[];
  ingredients: Array<{ meal_id: string; item_id: string }>;
  plan_entries: Array<{ meal_id: string | null; date: string }>;
  cases: Array<{
    description: string;
    filter: Partial<{
      query: string;
      include_items: string[];
      exclude_items: string[];
      max_minutes: number;
      difficulties: RecipeDifficulty[];
      courses: string[];
      cuisines: string[];
      diets: Diet[];
      tags: string[];
      history: { kind: 'never_cooked' } | { kind: 'not_cooked_in_weeks'; weeks: number };
    }>;
    sort: 'name' | 'recently_added' | 'last_cooked' | 'quickest';
    expected: string[];
  }>;
}

const fixture: Fixture = JSON.parse(
  readFileSync(fileURLToPath(new URL('../../../../docs/fixtures/meal-filter.json', import.meta.url)), 'utf8'),
);

const SORTS: Record<Fixture['cases'][number]['sort'], MealFilter['sort']> = {
  name: 'name',
  recently_added: 'recent',
  last_cooked: 'last_cooked',
  quickest: 'quickest',
};

function history(h: Fixture['cases'][number]['filter']['history']): MealFilter['history'] {
  if (!h) return undefined;
  if (h.kind === 'never_cooked') return 'never';
  const key = (Object.keys(HISTORY_WEEKS) as Array<keyof typeof HISTORY_WEEKS>).find((k) => HISTORY_WEEKS[k] === h.weeks);
  if (!key) throw new Error(`no history option for ${h.weeks} weeks`);
  return key;
}

describe('meal filter fixtures (docs/fixtures/meal-filter.json)', () => {
  const ingredientsByMeal = new Map<string, MealIngredientRow[]>();
  fixture.ingredients.forEach((i, n) => {
    const list = ingredientsByMeal.get(i.meal_id) ?? [];
    list.push({ id: `ing-${n}`, ...i });
    ingredientsByMeal.set(i.meal_id, list);
  });
  const planEntries: PlanEntryRow[] = fixture.plan_entries.map((p, n) => ({
    id: `plan-${n}`,
    date: p.date,
    slot: MealSlot.Dinner,
    meal_id: p.meal_id ?? undefined,
    free_text: p.meal_id ? undefined : 'Leftovers',
  }));
  const ctx = { ingredientsByMeal, items: new Map(fixture.items.map((i) => [i.id, i])), planEntries, today: fixture.today };

  for (const c of fixture.cases) {
    it(c.description, () => {
      const f = c.filter;
      const filter: MealFilter = {
        query: f.query ?? '',
        include: f.include_items ?? [],
        exclude: f.exclude_items ?? [],
        maxMinutes: f.max_minutes,
        difficulty: f.difficulties ?? [],
        course: f.courses ?? [],
        cuisine: f.cuisines ?? [],
        diets: f.diets ?? [],
        tags: f.tags ?? [],
        history: history(f.history),
        sort: SORTS[c.sort],
      };
      // Input order must not matter.
      const meals = [...fixture.meals].reverse();
      expect(filterMeals(meals, filter, ctx).map((m) => m.id)).toEqual(c.expected);
    });
  }
});

describe('meal filter helpers', () => {
  it('folds case, diacritics and whitespace', () => {
    expect(fold('  Crème   Brûlée ')).toBe('creme brulee');
    expect(fold('Jalapeño')).toBe('jalapeno');
  });

  it('reads the creation time of UUIDv7 ids only', () => {
    expect(createdAt('01900000-0001-7000-8000-000000000001')).toBe(0x019000000001);
    expect(createdAt('6f1c2a10-0000-4000-8000-000000000006')).toBeUndefined();
    expect(createdAt('nope')).toBeUndefined();
  });

  it('builds options from the catalog, once per folded value', () => {
    const meal = (id: string, course: string[], cuisine?: string, tags: string[] = []): MealRow => ({ id, name: id, default_servings: 2, course, cuisine, tags });
    const o = filterOptions([meal('a', ['Main'], 'Italian', ['quick']), meal('b', ['main', 'Side'], 'italian', ['Quick']), meal('c', ['Main'], ' ')]);
    expect(o.course).toEqual(['Main', 'Side']);
    expect(o.cuisine).toEqual(['Italian']); // a tie goes to the first spelling in code-unit order
    expect(o.tags).toEqual(['Quick']);
  });

  it('round-trips through the URL query', () => {
    const f: MealFilter = {
      query: 'pasta',
      include: ['i1', 'i2'],
      exclude: ['i3'],
      maxMinutes: 30,
      difficulty: [RecipeDifficulty.Easy],
      course: ['Main'],
      cuisine: ['Italian'],
      diets: [Diet.Vegan],
      tags: ['quick'],
      history: 'not_4w',
      sort: 'quickest',
    };
    const p = filterToQuery(f);
    expect(filterFromQuery(new URLSearchParams(p.toString()))).toEqual(f);
    expect(filterToQuery(EMPTY_FILTER).toString()).toBe('');
    expect(activeFilterCount(f)).toBe(10);
  });

  it('ignores invalid query values', () => {
    const f = filterFromQuery(new URLSearchParams('time=25&sort=bogus&diet=keto&difficulty=extreme&history=x&with=a&with=a'));
    expect(f).toEqual({ ...EMPTY_FILTER, include: ['a'] });
  });

  it('formats minutes', () => {
    expect(formatMinutes(45)).toBe('45 min');
    expect(formatMinutes(60)).toBe('1 h');
    expect(formatMinutes(95)).toBe('1 h 35 min');
  });
});
