import { describe, expect, it } from 'vitest';
import { Diet, RecipeDifficulty } from '../api/tasky-api';
import {
  draftDirty,
  draftFromMeal,
  emptyDraft,
  groupBySection,
  hasErrors,
  ingredientChanges,
  mealChanges,
  mealData,
  move,
  newKey,
  parseIngredientLine,
  scaledAmount,
  splitIngredients,
  splitSteps,
  stepRuns,
  validateDraft,
  type MealDraft,
} from './recipe';
import type { ItemRow, MealIngredientRow, MealRow } from './rows';

describe('pasting steps', () => {
  it('splits lines and strips numbering', () => {
    const text = '1. Boil water.\n\n2) Add pasta\nStep 3: Drain.\n  Step 4 - Serve  \n- Enjoy\n10. Done';
    expect(splitSteps(text).map((s) => s.text)).toEqual(['Boil water.', 'Add pasta', 'Drain.', 'Serve', 'Enjoy', 'Done']);
  });

  it('keeps numbers that are part of the text', () => {
    expect(splitSteps('Bake 20 minutes.\n180 °C is enough').map((s) => s.text)).toEqual(['Bake 20 minutes.', '180 °C is enough']);
  });

  it('turns "Heading:" lines into sections', () => {
    expect(splitSteps('For the sauce:\n1. Fry onions\n2. Add tomatoes\nAssembly:\nLayer it', 'Prep')).toEqual([
      { text: 'Fry onions', section: 'For the sauce' },
      { text: 'Add tomatoes', section: 'For the sauce' },
      { text: 'Layer it', section: 'Assembly' },
    ]);
    expect(splitSteps('Mix', 'Dough')).toEqual([{ text: 'Mix', section: 'Dough' }]);
    expect(splitSteps('Mix', '')).toEqual([{ text: 'Mix', section: undefined }]);
  });
});

describe('pasting ingredients', () => {
  it('reads amount, unit, name and note', () => {
    expect(parseIngredientLine('200 g flour')).toEqual({ name: 'flour', amount: 200, unit: 'g', note: undefined });
    expect(parseIngredientLine('200g flour')).toMatchObject({ name: 'flour', amount: 200, unit: 'g' });
    expect(parseIngredientLine('1,5 kg potatoes')).toMatchObject({ name: 'potatoes', amount: 1.5, unit: 'kg' });
    expect(parseIngredientLine('2 tablespoons olive oil')).toMatchObject({ name: 'olive oil', amount: 2, unit: 'tbsp' });
    expect(parseIngredientLine('2 EL Olivenöl')).toMatchObject({ name: 'Olivenöl', amount: 2, unit: 'tbsp' });
    expect(parseIngredientLine('1/2 tsp salt')).toMatchObject({ name: 'salt', amount: 0.5, unit: 'tsp' });
    expect(parseIngredientLine('1 1/2 cups milk, warm')).toEqual({ name: 'milk', amount: 1.5, unit: 'cups', note: 'warm' });
    expect(parseIngredientLine('½ lemon')).toMatchObject({ name: 'lemon', amount: 0.5, unit: undefined });
    expect(parseIngredientLine('2 cloves garlic (crushed)')).toEqual({ name: 'garlic', amount: 2, unit: 'cloves', note: 'crushed' });
    expect(parseIngredientLine('3 eggs')).toEqual({ name: 'eggs', amount: 3, unit: undefined, note: undefined });
    expect(parseIngredientLine('2-3 carrots')).toMatchObject({ name: 'carrots', amount: 3 });
    expect(parseIngredientLine('- Salt')).toEqual({ name: 'Salt', amount: undefined, unit: undefined, note: undefined });
    expect(parseIngredientLine('100 ml of cream')).toMatchObject({ name: 'cream', amount: 100, unit: 'ml' });
    expect(parseIngredientLine('   ')).toBeUndefined();
  });

  it('splits lines with sections', () => {
    expect(splitIngredients('Dough:\n500 g flour\n\n1 pcs egg\nFilling:\nApples')).toEqual([
      { name: 'flour', amount: 500, unit: 'g', note: undefined, section: 'Dough' },
      { name: 'egg', amount: 1, unit: 'pcs', note: undefined, section: 'Dough' },
      { name: 'Apples', amount: undefined, unit: undefined, note: undefined, section: 'Filling' },
    ]);
  });
});

describe('sections and scaling', () => {
  it('groups by first appearance', () => {
    const g = groupBySection([{ section: 'A', n: 1 }, { n: 2 }, { section: 'A ', n: 3 }, { section: '', n: 4 }]);
    expect(g.map((s) => [s.title, s.items.map((x) => x.n)])).toEqual([
      ['A', [1, 3]],
      [undefined, [2, 4]],
    ]);
  });

  it('splits steps into runs, numbered throughout', () => {
    const runs = stepRuns([{ text: 'a', section: 'X' }, { text: 'b', section: 'X' }, { text: 'c' }, { text: 'd', section: 'X' }]);
    expect(runs.map((r) => [r.title, r.items.map((i) => i.index)])).toEqual([
      ['X', [0, 1]],
      [undefined, [2]],
      ['X', [3]],
    ]);
  });

  it('scales and formats amounts', () => {
    expect(scaledAmount(300, 'g', 5)).toBe('1.5 kg');
    expect(scaledAmount(2, 'tbsp', 0.5)).toBe('1 tbsp');
    expect(scaledAmount(2, undefined, 2)).toBe('4');
    expect(scaledAmount(1, 'can', 3)).toBe('3 can');
    expect(scaledAmount(undefined, 'pinch', 3)).toBe('pinch');
  });

  it('moves list elements', () => {
    expect(move([1, 2, 3], 0, 2)).toEqual([2, 3, 1]);
    expect(move([1, 2, 3], 2, 0)).toEqual([3, 1, 2]);
    expect(move([1, 2, 3], 2, 5)).toEqual([1, 2, 3]);
  });
});

describe('editor change detection', () => {
  const items = new Map<string, ItemRow>([
    ['i1', { id: 'i1', name: 'Flour' }],
    ['i2', { id: 'i2', name: 'Eggs' }],
  ]);
  const meal: MealRow = {
    id: 'm',
    name: 'Pancakes',
    default_servings: 2,
    steps: [{ text: 'Mix' }, { text: 'Fry', section: 'Pan' }],
    prep_minutes: 5,
    tags: ['quick'],
    course: ['Breakfast'],
    diets: [Diet.Vegetarian],
  };
  const ings: MealIngredientRow[] = [
    { id: 'a', meal_id: 'm', item_id: 'i1', amount: 200, unit: 'g' },
    { id: 'b', meal_id: 'm', item_id: 'i2', amount: 2 },
  ];
  const base = () => draftFromMeal(meal, ings, items);

  it('finds nothing in an untouched form', () => {
    expect(mealChanges(base(), base())).toEqual([]);
    expect(draftDirty(base(), base())).toBe(false);
  });

  it('ignores whitespace-only and order-insensitive edits', () => {
    const d = base();
    d.name = '  Pancakes ';
    d.prep = '5';
    d.diets = [Diet.Vegetarian];
    d.steps.push({ key: newKey(), text: '   ', section: '' });
    d.ingredients.push({ key: newKey(), name: '', amount: '', unit: '', note: '', section: '' });
    d.ingredients[1].name = 'eggs';
    expect(draftDirty(base(), d)).toBe(false);
  });

  it('sends only the changed fields', () => {
    const d = base();
    d.prep = '';
    d.cook = '15';
    d.steps = [d.steps[1], d.steps[0]];
    d.difficulty = RecipeDifficulty.Easy;
    d.tags = ['quick', 'Kids', 'kids'];
    expect(mealChanges(base(), d)).toEqual([
      { type: 'steps', value: [{ text: 'Fry', section: 'Pan' }, { text: 'Mix', section: undefined }] },
      { type: 'prep_minutes', value: undefined },
      { type: 'cook_minutes', value: 15 },
      { type: 'tags', value: ['quick', 'Kids'] },
      { type: 'difficulty', value: RecipeDifficulty.Easy },
    ]);
  });

  it('diffs ingredients per field', () => {
    const d = base();
    d.ingredients[0].amount = '250';
    d.ingredients[0].section = 'Batter';
    d.ingredients.splice(1, 1);
    d.ingredients.push({ key: newKey(), name: 'Milk', amount: '0,5', unit: 'l', note: '', section: 'Batter' });
    expect(ingredientChanges(base(), d)).toEqual({
      added: [{ name: 'Milk', amount: 0.5, unit: 'l', note: undefined, section: 'Batter' }],
      changed: [{ id: 'a', amount: 250, section: 'Batter' }],
      removed: ['b'],
    });
  });

  it('validates', () => {
    const d: MealDraft = { ...emptyDraft(), prep: '-1', servings: '0' };
    d.ingredients.push({ key: 'x', name: '', amount: '2', unit: '', note: '', section: '' });
    d.ingredients.push({ key: 'y', name: 'Salt', amount: 'lots', unit: '', note: '', section: '' });
    d.ingredients.push({ key: 'z', name: '', amount: '', unit: '', note: '', section: '' });
    const e = validateDraft(d);
    expect(e.name).toBeDefined();
    expect(e.servings).toBeDefined();
    expect(e.prep).toBeDefined();
    expect([...e.ingredients]).toEqual(['x', 'y']);
    expect(hasErrors(validateDraft({ ...emptyDraft(), name: 'Toast' }))).toBe(false);
  });

  it('builds stored data', () => {
    const d = { ...emptyDraft(), name: ' Toast ', cuisine: ' ', imageUrl: ' https://x/y.jpg ', course: ['Breakfast', ' '] };
    expect(mealData(d)).toMatchObject({ name: 'Toast', default_servings: 2, cuisine: undefined, image_url: 'https://x/y.jpg', course: ['Breakfast'] });
  });
});
