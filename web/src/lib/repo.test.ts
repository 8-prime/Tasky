import { beforeEach, describe, expect, it } from 'vitest';
import { RecipeDifficulty } from './api/tasky-api';
import { snapshot } from './data';
import { draftFromMeal, emptyDraft, newKey } from './domain/recipe';
import { Repository } from './repo';
import { Hlc } from './sync/hlc';
import { LocalStore } from './sync/localStore';

describe('Repository: recipe editor', () => {
  let store: LocalStore;
  let repo: Repository;
  const db = () => snapshot(store);
  const outbox = () => store.takeBatch(10_000).map((r) => r.op.action);

  beforeEach(() => {
    store = new LocalStore(() => 'a');
    repo = new Repository(store, new Hlc('t'), () => {});
  });

  const ing = (name: string, amount = '', unit = '', section = '') => ({ key: newKey(), name, amount, unit, note: '', section });

  it('creates a meal with recipe and ingredients, sharing new items', () => {
    const id = repo.createMealFromDraft({
      ...emptyDraft(),
      name: 'Pie',
      cook: '45',
      steps: [{ key: newKey(), text: 'Bake', section: '' }],
      ingredients: [ing('Flour', '300', 'g', 'Dough'), ing('flour', '50', 'g', 'Crumble'), ing('')],
    });
    const meal = db().mealsById.get(id)!;
    expect(meal).toMatchObject({ name: 'Pie', cook_minutes: 45, steps: [{ text: 'Bake' }] });
    const ings = db().ingredientsByMeal.get(id)!;
    expect(ings).toHaveLength(2);
    expect(ings[0].item_id).toBe(ings[1].item_id);
    expect(ings.map((i) => i.section)).toEqual(['Dough', 'Crumble']);
    expect(db().items.size).toBe(1);
  });

  it('saves only what changed', () => {
    const id = repo.createMealFromDraft({ ...emptyDraft(), name: 'Pie', ingredients: [ing('Flour', '300', 'g'), ing('Butter', '100', 'g')] });
    const base = draftFromMeal(db().mealsById.get(id)!, db().ingredientsByMeal.get(id)!, db().items);
    outbox();
    const draft = structuredClone(base);
    draft.difficulty = RecipeDifficulty.Hard;
    draft.ingredients[0].amount = '350';
    draft.ingredients[1].name = 'Margarine';
    draft.ingredients.push(ing('Sugar', '1', 'tbsp'));
    repo.saveMealDraft(db().mealsById.get(id)!, base, draft);
    const actions = outbox();
    expect(actions.map((a) => (a.type === 'create' ? `create ${a.value.type}` : a.type === 'delete' ? 'delete' : `${a.type} ${a.value.type}`))).toEqual([
      'set_meal difficulty',
      'set_meal_ingredient amount',
      'create item',
      'set_meal_ingredient item_id',
      'create item',
      'create meal_ingredient',
    ]);
    expect(db().ingredientsByMeal.get(id)!.map((i) => db().items.get(i.item_id)!.name)).toEqual(['Flour', 'Margarine', 'Sugar']);
  });
});

describe('Repository: grocery list entries', () => {
  let store: LocalStore;
  let repo: Repository;
  const db = () => snapshot(store);
  const outbox = () => store.takeBatch(10_000).map((r) => r.op.action);
  const only = (listId: string) => db().contributions.filter((c) => c.list_id === listId);

  beforeEach(() => {
    store = new LocalStore(() => 'a');
    repo = new Repository(store, new Hlc('t'), () => {});
  });

  it('adds an amount to an item added without one, sending only what changed', () => {
    const listId = repo.createList('Groceries');
    repo.addToList(listId, 'Milk', undefined, undefined);
    outbox();
    repo.updateContribution(only(listId)[0], 2, ' l ', '  ');
    expect(only(listId)[0]).toMatchObject({ amount: 2, unit: 'l' });
    expect(only(listId)[0].note ?? undefined).toBeUndefined();
    expect(outbox().map((a) => (a.type === 'set_contribution' ? a.value : a))).toEqual([
      { type: 'amount', value: 2 },
      { type: 'unit', value: 'l' },
    ]);
  });

  it('clears an amount and changes the note', () => {
    const listId = repo.createList('Groceries');
    repo.addToList(listId, 'Flour', 500, 'g', 'fine');
    repo.updateContribution(only(listId)[0], undefined, '', 'whole wheat');
    const c = only(listId)[0];
    expect(c.amount ?? undefined).toBeUndefined();
    expect(c.unit ?? undefined).toBeUndefined();
    expect(c.note).toBe('whole wheat');
  });

  it('sends nothing when nothing changed', () => {
    const listId = repo.createList('Groceries');
    repo.addToList(listId, 'Eggs', 6, undefined);
    outbox();
    repo.updateContribution(only(listId)[0], 6, '', undefined);
    expect(outbox()).toEqual([]);
  });
});
