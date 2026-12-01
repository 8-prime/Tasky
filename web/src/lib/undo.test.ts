import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { EntityKind, ListKind, MealSlot, type EntityData, type OpAction } from './api/tasky-api';
import { snapshot } from './data';
import { Repository } from './repo';
import { Hlc } from './sync/hlc';
import { LocalStore } from './sync/localStore';
import { applyOp, inverseOp } from './sync/opApplier';
import { clearedText, Toasts, UNDO_TIMEOUT_MS } from './toasts.svelte';

const milk: EntityData = { type: 'item', value: { name: 'Milk', default_unit: 'l' } };
const contribution: EntityData = {
  type: 'contribution',
  value: { list_id: 'L', item_id: 'I', amount: 1, unit: 'l', purchased: false, archived: false },
};

describe('inverseOp', () => {
  it('recreates what a delete removed and deletes what a create added', () => {
    expect(inverseOp(milk, { type: 'delete', value: EntityKind.Item })).toEqual({ type: 'create', value: milk });
    expect(inverseOp(undefined, { type: 'delete', value: EntityKind.Item })).toBeUndefined();
    expect(inverseOp(undefined, { type: 'create', value: milk })).toEqual({ type: 'delete', value: EntityKind.Item });
  });

  it('writes a field’s old value back, including a missing one', () => {
    expect(inverseOp(milk, { type: 'set_item', value: { type: 'name', value: 'Oat milk' } })).toEqual({
      type: 'set_item',
      value: { type: 'name', value: 'Milk' },
    });
    expect(inverseOp(milk, { type: 'set_item', value: { type: 'category_id', value: 'c' } })).toEqual({
      type: 'set_item',
      value: { type: 'category_id', value: undefined },
    });
    expect(inverseOp(undefined, { type: 'set_item', value: { type: 'name', value: 'x' } })).toBeUndefined();
  });

  it('restores the state when the inverses are applied in reverse', () => {
    const actions: OpAction[] = [
      { type: 'set_contribution', value: { type: 'purchased', value: true } },
      { type: 'set_contribution', value: { type: 'archived', value: true } },
      { type: 'delete', value: EntityKind.Contribution },
    ];
    let state: EntityData | undefined = contribution;
    const undo = actions.map((a) => {
      const inv = inverseOp(state, a)!;
      state = applyOp(state, a, 'me');
      return inv;
    });
    expect(state).toBeUndefined();
    const restored = undo.reverse().reduce<EntityData | undefined>((s, a) => applyOp(s, a, 'me'), state);
    expect(restored).toEqual({ ...contribution, value: { ...contribution.value, purchased_by: undefined } });
  });
});

describe('Repository undo', () => {
  let store: LocalStore;
  let repo: Repository;
  const db = () => snapshot(store);
  const outbox = () => store.takeBatch(10_000).map((r) => r.op);

  beforeEach(() => {
    store = new LocalStore(() => 'a');
    repo = new Repository(store, new Hlc('t'), () => {});
  });

  it('brings a meal back with its ingredients and plan entries', () => {
    const mealId = repo.createMeal('Pasta', 2);
    repo.addIngredient(mealId, 'Tomatoes', 400, 'g');
    repo.addIngredient(mealId, 'Spaghetti', 500, 'g');
    const entryId = repo.createPlanEntry({
      date: '2026-12-01', slot: MealSlot.Dinner, ownerUserId: undefined, mealId, freeText: undefined, servings: undefined, note: undefined,
    });
    const before = db();
    const meal = before.mealsById.get(mealId)!;

    const undo = repo.deleteMeal(meal)!;
    expect(db().mealsById.has(mealId)).toBe(false);
    expect(db().planEntries.find((e) => e.id === entryId)?.free_text).toBe('Pasta');
    const deletedAt = outbox().length;

    repo.undo(undo);
    const after = db();
    expect(after.mealsById.get(mealId)).toEqual(meal);
    expect(after.ingredientsByMeal.get(mealId)).toEqual(before.ingredientsByMeal.get(mealId));
    expect(after.planEntries).toEqual(before.planEntries);

    // The meal comes back first; the entry gets its meal back before its text is cleared.
    store.releaseInFlight();
    const all = outbox();
    const undoOps = all.slice(deletedAt);
    expect(undoOps[0]).toMatchObject({ entity_id: mealId, action: { type: 'create' } });
    expect(undoOps.filter((o) => o.entity_id === entryId).map((o) => (o.action.value as { type: string }).type)).toEqual(['meal_id', 'free_text']);
    // Every op is newer than the ones before it, so the undo wins over the delete everywhere.
    expect(all.every((o, i) => i === 0 || all[i - 1].hlc < o.hlc)).toBe(true);
  });

  it('undoes "clear checked" by unarchiving, counting lines', () => {
    const listId = repo.createList('Groceries');
    const milkId = repo.addToList(listId, 'Milk', 1, 'l');
    repo.addToList(listId, 'Milk', 1, 'l');
    const bread = repo.addToList(listId, 'Bread', undefined, undefined);
    repo.checkLine(listId, milkId);
    repo.checkLine(listId, bread);

    const undo = repo.clearChecked(listId)!;
    expect(undo.count).toBe(2);
    expect(db().contributions.every((c) => c.archived)).toBe(true);

    repo.undo(undo);
    expect(db().contributions.map((c) => [c.purchased, c.archived])).toEqual([[true, false], [true, false], [true, false]]);
  });

  it('brings a list back with its entries', () => {
    const listId = repo.createList('Packing', ListKind.Checklist);
    repo.addEntry(listId, 'Socks');
    repo.addEntry(listId, 'Charger');
    repo.setEntryChecked(db().listEntries[0].id, true);
    const before = db().listEntries;

    const undo = repo.deleteList(listId)!;
    expect(db().lists).toEqual([]);
    expect(db().listEntries).toEqual([]);

    repo.undo(undo);
    expect(db().lists.map((l) => l.id)).toEqual([listId]);
    expect(db().listEntries).toEqual(before);
  });

  it('puts items back into a deleted category', () => {
    const category = repo.createCategory('Snacks');
    const listId = repo.createList('Groceries');
    const chips = repo.addToList(listId, 'Chips', undefined, undefined, undefined, category);

    const undo = repo.deleteCategory(category)!;
    expect(db().items.get(chips)?.category_id).toBeUndefined();

    repo.undo(undo);
    expect(db().items.get(chips)?.category_id).toBe(category);
  });

  it('returns nothing to undo when nothing changed', () => {
    const listId = repo.createList('Todo', ListKind.Checklist);
    expect(repo.clearCheckedEntries(listId)).toBeUndefined();
  });
});

describe('Toasts', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('runs the undo once and closes the toast', () => {
    const toasts = new Toasts();
    const undo = vi.fn();
    const id = toasts.offerUndo('Deleted “Milk”', undo);
    toasts.act(id);
    toasts.act(id);
    expect(undo).toHaveBeenCalledTimes(1);
    expect(toasts.items).toEqual([]);
  });

  it('shows only the latest undo, next to other messages', () => {
    const toasts = new Toasts();
    toasts.show('Copied');
    toasts.offerUndo('Deleted “Milk”', () => {});
    toasts.offerUndo('Deleted “Bread”', () => {});
    expect(toasts.items.map((t) => t.text)).toEqual(['Copied', 'Deleted “Bread”']);
  });

  it('expires after the undo timeout', () => {
    const toasts = new Toasts();
    toasts.offerUndo('Deleted “Milk”', () => {});
    vi.advanceTimersByTime(UNDO_TIMEOUT_MS - 1);
    expect(toasts.items).toHaveLength(1);
    vi.advanceTimersByTime(1);
    expect(toasts.items).toHaveLength(0);
  });

  it('words the "clear checked" message', () => {
    expect(clearedText(1)).toBe('Cleared 1 item');
    expect(clearedText(5)).toBe('Cleared 5 items');
  });
});
