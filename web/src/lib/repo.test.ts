import { beforeEach, describe, expect, it } from 'vitest';
import { RecipeDifficulty, type OpAction } from './api/tasky-api';
import { snapshot } from './data';
import { balances, type LineInput } from './domain/expenses';
import { draftFromMeal, emptyDraft, newKey } from './domain/recipe';
import type { ExpenseLineRow } from './domain/rows';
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

describe('Repository: itemized expenses', () => {
  let store: LocalStore;
  let repo: Repository;
  const db = () => snapshot(store);
  const outbox = () => store.takeBatch(10_000).map((r) => r.op);
  const describeOp = (a: OpAction) => (a.type === 'create' ? `create ${a.value.type}` : a.type === 'delete' ? `delete ${a.value}` : `${a.type} ${a.value.type}`);
  const input = (lines: LineInput[]) => ({
    description: 'Shop',
    amountMinor: 4250,
    currency: 'EUR',
    date: '2026-12-01',
    paidBy: 'a',
    splitAmong: ['a', 'b'],
    lines,
  });
  const asInput = (l: ExpenseLineRow): LineInput => ({ id: l.id, name: l.name, amountMinor: l.amount_minor, splitAmong: l.split_among });

  beforeEach(() => {
    store = new LocalStore(() => 'a');
    repo = new Repository(store, new Hlc('t'), () => {});
  });

  it('creates an expense with its lines in one batch', () => {
    const id = repo.createExpense(
      input([
        { name: 'Shampoo', amountMinor: 399, splitAmong: ['b'] },
        { name: 'Deposit return', amountMinor: -25, splitAmong: ['a', 'b'] },
      ]),
    );
    expect(outbox().map((o) => describeOp(o.action))).toEqual(['create expense', 'create expense_line', 'create expense_line']);
    expect(db().linesOf(id).map((l) => [l.name, l.amount_minor, l.position, l.expense_id])).toEqual([
      ['Shampoo', 399, 0, id],
      ['Deposit return', -25, 1, id],
    ]);
  });

  it('keeps concurrent edits to different lines', () => {
    const id = repo.createExpense(input([{ name: 'Milk', amountMinor: 100, splitAmong: ['a'] }, { name: 'Soap', amountMinor: 300, splitAmong: ['b'] }]));
    const expense = db().expenses[0];
    const base = db().linesOf(id);
    outbox();
    // Two dialogs opened on the same lines; the first saves a new name for Milk.
    repo.updateExpense(expense, input([{ ...asInput(base[0]), name: 'Oat milk' }, asInput(base[1])]), base);
    const first = outbox();
    expect(first.map((o) => [o.entity_id, describeOp(o.action)])).toEqual([[base[0].id, 'set_expense_line name']]);
    // The second only changes Soap's amount, so it doesn't write Milk back.
    repo.updateExpense(expense, input([asInput(base[0]), { ...asInput(base[1]), amountMinor: 350 }]), base);
    expect(outbox().map((o) => [o.entity_id, describeOp(o.action)])).toEqual([[base[1].id, 'set_expense_line amount_minor']]);
    expect(db().linesOf(id).map((l) => [l.name, l.amount_minor])).toEqual([
      ['Oat milk', 100],
      ['Soap', 350],
    ]);
  });

  it('goes back to an equal split when every line is removed', () => {
    const id = repo.createExpense(input([{ name: 'Milk', amountMinor: 100, splitAmong: ['a'] }]));
    const base = db().linesOf(id);
    repo.updateExpense(db().expenses[0], input([]), base);
    expect(db().linesOf(id)).toEqual([]);
    expect(Object.fromEntries(balances(db().expenses, db().linesOf).get('EUR')!)).toEqual({ a: 2125, b: -2125 });
  });

  it('deletes lines with their expense and undoes expense first', () => {
    const id = repo.createExpense(input([{ name: 'Milk', amountMinor: 100, splitAmong: ['a'] }, { name: 'Soap', amountMinor: 300, splitAmong: ['b'] }]));
    outbox();
    const undo = repo.deleteExpense(id)!;
    expect(outbox().map((o) => describeOp(o.action))).toEqual(['delete expense_line', 'delete expense_line', 'delete expense']);
    expect(db().expenses).toEqual([]);
    repo.undo(undo);
    expect(outbox().map((o) => describeOp(o.action))).toEqual(['create expense', 'create expense_line', 'create expense_line']);
    expect(db().linesOf(id).map((l) => l.name)).toEqual(['Milk', 'Soap']);
  });

  it('ignores lines whose expense is gone', () => {
    const id = repo.createExpense(input([]));
    repo.deleteExpense(id);
    // A line written to the deleted expense, e.g. by a device that was offline.
    store.commit([
      { entity_id: 'l', hlc: '1', action: { type: 'create', value: { type: 'expense_line', value: { expense_id: id, name: 'x', amount_minor: 5, split_among: ['b'], position: 0 } } } },
    ]);
    expect(store.get('l')?.type).toBe('expense_line');
    expect(db().linesByExpense.size).toBe(0);
    expect(db().linesOf(id)).toEqual([]);
  });
});
