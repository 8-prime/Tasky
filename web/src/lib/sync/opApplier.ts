import { EntityKind, type EntityData, type Op, type OpAction } from '../api/tasky-api';

/** Kind of entity a set op targets, by its `action.type`. */
const SET_KINDS: Record<string, EntityKind> = {
  set_item: EntityKind.Item,
  set_list: EntityKind.List,
  set_contribution: EntityKind.Contribution,
  set_meal: EntityKind.Meal,
  set_meal_ingredient: EntityKind.MealIngredient,
  set_plan_entry: EntityKind.PlanEntry,
  set_list_entry: EntityKind.ListEntry,
  set_expense: EntityKind.Expense,
  set_category: EntityKind.Category,
  set_store: EntityKind.Store,
  set_expense_line: EntityKind.ExpenseLine,
};

export function actionKind(action: OpAction): EntityKind {
  switch (action.type) {
    case 'create':
      return action.value.type as EntityKind;
    case 'delete':
      return action.value;
    default:
      return SET_KINDS[action.type];
  }
}

/** Same rule as the server: lowercase, trimmed, single-spaced. */
export function normalizeName(name: string): string {
  return name
    .split(/\s+/)
    .filter((w) => w.length > 0)
    .join(' ')
    .toLowerCase();
}

/**
 * Applies one op to local entity state, the way the server would if it were the newest write.
 * Used for optimistic edits and to re-apply the pending outbox on top of server state.
 * `undefined` means the entity doesn't exist (or is deleted).
 *
 * Every set op's field `type` is the name of the field it sets (see `tasky-api`), so fields are
 * applied generically. `purchased_by` / `checked_by` follow `purchased` / `checked`, as on the
 * server, with [me] as the user who checked.
 */
export function applyOp(current: EntityData | undefined, action: OpAction, me: string | undefined): EntityData | undefined {
  if (current && current.type !== actionKind(action)) return current;
  switch (action.type) {
    case 'create': {
      const data = action.value;
      if (data.type === 'contribution') {
        return { type: 'contribution', value: { ...data.value, purchased_by: data.value.purchased ? me : undefined } };
      }
      if (data.type === 'list_entry') {
        return { type: 'list_entry', value: { ...data.value, checked_by: data.value.checked ? me : undefined } };
      }
      return data;
    }
    case 'delete':
      return undefined;
    default: {
      if (!current) return undefined;
      const field = action.value as { type: string; value?: unknown };
      const value: Record<string, unknown> = { ...current.value, [field.type]: field.value };
      if (current.type === 'contribution' && field.type === 'purchased') value.purchased_by = field.value ? me : undefined;
      if (current.type === 'list_entry' && field.type === 'checked') value.checked_by = field.value ? me : undefined;
      return { type: current.type, value } as unknown as EntityData;
    }
  }
}

/**
 * The action that undoes [action] on an entity whose visible state before it was [current], or
 * undefined if there's nothing to restore. Deletes are undone by creating the entity again
 * (existence is a clocked register on the server, so a newer create revives a tombstone),
 * creates by deleting, and a field write by writing the field's old value back.
 */
export function inverseOp(current: EntityData | undefined, action: OpAction): OpAction | undefined {
  switch (action.type) {
    case 'delete':
      return current && { type: 'create', value: current };
    case 'create':
      return current ? { type: 'create', value: current } : { type: 'delete', value: action.value.type as EntityKind };
    default: {
      if (!current || current.type !== actionKind(action)) return undefined;
      const field = action.value as { type: string };
      const old = (current.value as unknown as Record<string, unknown>)[field.type];
      return { type: action.type, value: { type: field.type, value: old } } as OpAction;
    }
  }
}

export function materialize(base: EntityData | undefined, ops: Op[], me: string | undefined): EntityData | undefined {
  return ops.reduce<EntityData | undefined>((acc, op) => applyOp(acc, op.action, me), base);
}

/**
 * Rewrites an op so it no longer mentions a merged item ID ([alias] → [target]).
 * The server does the same mapping, so this only keeps local replays consistent.
 * Returns the same object if nothing changed.
 */
export function remapItem(op: Op, alias: string, target: string): Op {
  const id = op.entity_id === alias && actionKind(op.action) === EntityKind.Item ? target : op.entity_id;
  let action = op.action;
  if (action.type === 'create') {
    const d = action.value;
    if ((d.type === 'contribution' || d.type === 'meal_ingredient') && d.value.item_id === alias) {
      action = { type: 'create', value: { type: d.type, value: { ...d.value, item_id: target } } as EntityData };
    }
  } else if (action.type === 'set_meal_ingredient' && action.value.type === 'item_id' && action.value.value === alias) {
    action = { type: 'set_meal_ingredient', value: { type: 'item_id', value: target } };
  }
  return id === op.entity_id && action === op.action ? op : { ...op, entity_id: id, action };
}
