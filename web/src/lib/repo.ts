import {
  EntityKind,
  ExpenseKind,
  ListKind,
  type ContributionData,
  type EntityData,
  type ExpenseData,
  type ExpenseField,
  type ExpenseLineField,
  type MealIngredientField,
  type MealSlot,
  type Op,
  type OpAction,
  type PlanEntryField,
} from './api/tasky-api';
import { snapshot } from './data';
import type { ProposedContribution } from './domain/mealPlanning';
import { lineChanges, type LineInput, type LineValues } from './domain/expenses';
import { emptyDraft, ingredientChanges, mealChanges, mealData, type IngredientValues, type MealDraft } from './domain/recipe';
import type { ContributionRow, ExpenseLineRow, ExpenseRow, MealIngredientRow, MealRow, PlanEntryRow } from './domain/rows';
import type { Hlc } from './sync/hlc';
import type { LocalStore, UndoStep } from './sync/localStore';
import { normalizeName } from './sync/opApplier';
import { v7 } from './sync/uuids';

/** Trimmed text, or undefined when blank. */
export function clean(s: string | undefined | null): string | undefined {
  const t = s?.trim();
  return t ? t : undefined;
}

/** Stored on settlements, which the app labels from payer and recipient instead. */
export const SETTLEMENT_DESCRIPTION = 'Settle up';

export interface PlanEntryInput {
  date: string;
  slot: MealSlot;
  ownerUserId: string | undefined;
  mealId: string | undefined;
  freeText: string | undefined;
  servings: number | undefined;
  note: string | undefined;
}

export interface ExpenseInput {
  description: string;
  amountMinor: number;
  currency: string;
  date: string;
  paidBy: string;
  splitAmong: string[];
  category?: string;
  note?: string;
  /** The expense's lines in display order (none: an equal split). Ignored for settlements. */
  lines?: LineInput[];
}

/**
 * What undoes a destructive edit (see [Repository.undo]). [count] is how many things were
 * removed, for the message.
 */
export interface Undo {
  readonly steps: UndoStep[];
  readonly count: number;
  readonly afterUndo?: () => void;
}

const sameSet = (a: string[], b: string[]) => a.length === b.length && new Set(a).size === new Set([...a, ...b]).size;

/**
 * Every user edit goes through here: it becomes ops that update the store optimistically and
 * land in the outbox, then a sync is requested. A port of the Android app's `TaskyRepository`.
 */
export class Repository {
  constructor(
    private readonly store: LocalStore,
    private readonly hlc: Hlc,
    private readonly onEdit: () => void,
  ) {}

  private get db() {
    return snapshot(this.store);
  }

  private op(id: string, action: OpAction): Op {
    return { entity_id: id, hlc: this.hlc.next(), action };
  }

  private create(id: string, data: EntityData): Op {
    return this.op(id, { type: 'create', value: data });
  }

  private delete(id: string, kind: EntityKind): Op {
    return this.op(id, { type: 'delete', value: kind });
  }

  private commit(ops: Op[]): void {
    this.undoable(ops);
  }

  /** Commits [ops] and returns what undoes them, or undefined if there was nothing to do. */
  private undoable(ops: Op[], count = 0, afterUndo?: () => void): Undo | undefined {
    if (ops.length === 0) return undefined;
    const steps = this.store.commit(ops);
    this.onEdit();
    return { steps, count, afterUndo };
  }

  /**
   * Reverts a destructive edit. Deleted entities are created again and changed fields get their
   * old values back, all with new clocks, so the undo syncs like any other edit and wins over
   * the delete on every device.
   */
  undo(undo: Undo): void {
    this.commit(undo.steps.map(([id, action]) => this.op(id, action)));
    undo.afterUndo?.();
  }

  // ---------- items ----------

  /**
   * Finds the catalog item with this name (ignoring case and spaces), or prepares ops creating
   * it. Fills in an unset category / default unit of an existing item.
   */
  private resolveItem(name: string, categoryId: string | undefined, defaultUnit: string | undefined): [string, Op[]] {
    const existing = this.db.itemsByName.get(normalizeName(name));
    if (existing) {
      const ops: Op[] = [];
      if (existing.category_id == null && categoryId != null) {
        ops.push(this.op(existing.id, { type: 'set_item', value: { type: 'category_id', value: categoryId } }));
      }
      if (!clean(existing.default_unit) && clean(defaultUnit)) {
        ops.push(this.op(existing.id, { type: 'set_item', value: { type: 'default_unit', value: clean(defaultUnit) } }));
      }
      return [existing.id, ops];
    }
    const id = v7();
    return [id, [this.create(id, { type: 'item', value: { name: name.trim(), default_unit: clean(defaultUnit), category_id: categoryId } })]];
  }

  /** [categoryId] undefined means automatic (from the name). */
  updateItem(id: string, name: string, categoryId: string | undefined, defaultUnit: string | undefined): void {
    const cur = this.db.items.get(id);
    if (!cur) return;
    const ops: Op[] = [];
    if (name.trim() !== cur.name && name.trim() !== '') ops.push(this.op(id, { type: 'set_item', value: { type: 'name', value: name.trim() } }));
    if (categoryId !== cur.category_id) ops.push(this.op(id, { type: 'set_item', value: { type: 'category_id', value: categoryId } }));
    if (clean(defaultUnit) !== cur.default_unit) ops.push(this.op(id, { type: 'set_item', value: { type: 'default_unit', value: clean(defaultUnit) } }));
    this.commit(ops);
  }

  /** Puts an item in a category by hand, or back to automatic with undefined. */
  setItemCategory(id: string, categoryId: string | undefined): void {
    const cur = this.db.items.get(id);
    if (cur && categoryId !== cur.category_id) this.commit([this.op(id, { type: 'set_item', value: { type: 'category_id', value: categoryId } })]);
  }

  // ---------- categories ----------

  createCategory(name: string): string {
    const id = v7();
    this.commit([this.create(id, { type: 'category', value: { name: name.trim().slice(0, 64) } })]);
    return id;
  }

  renameCategory(id: string, name: string): void {
    this.commit([this.op(id, { type: 'set_category', value: { type: 'name', value: name.trim().slice(0, 64) } })]);
  }

  /**
   * Deletes a category. Items that were put in it by hand go back to automatic. Store layouts
   * may keep its id; it's skipped when shown and dropped the next time the layout is edited.
   */
  deleteCategory(id: string): Undo | undefined {
    const ops = [...this.db.items.values()]
      .filter((i) => i.category_id === id)
      .map((i) => this.op(i.id, { type: 'set_item', value: { type: 'category_id', value: undefined } }));
    return this.undoable([...ops, this.delete(id, EntityKind.Category)]);
  }

  // ---------- stores ----------

  /** A new store starts with the default category order (an empty layout). */
  createStore(name: string): string {
    const id = v7();
    this.commit([this.create(id, { type: 'store', value: { name: name.trim(), category_order: [] } })]);
    return id;
  }

  renameStore(id: string, name: string): void {
    this.commit([this.op(id, { type: 'set_store', value: { type: 'name', value: name.trim() } })]);
  }

  /** Replaces the store's whole category order. */
  setStoreOrder(id: string, categoryIds: string[]): void {
    const cur = this.db.stores.find((s) => s.id === id);
    if (!cur) return;
    const order = [...new Set(categoryIds)];
    if (order.join(',') !== cur.category_order.join(',')) {
      this.commit([this.op(id, { type: 'set_store', value: { type: 'category_order', value: order } })]);
    }
  }

  /**
   * Moves a category [by] places in the store's layout, based on what's stored right now. Saves
   * the whole order, so categories that were only there by default become part of the layout.
   */
  moveStoreCategory(storeId: string, categoryId: string, by: number): void {
    const cur = this.db.stores.find((s) => s.id === storeId);
    if (!cur) return;
    const order = this.db.categories.ordered(cur).map((c) => c.id);
    const from = order.indexOf(categoryId);
    const to = from + by;
    if (from < 0 || to < 0 || to >= order.length) return;
    order.splice(to, 0, ...order.splice(from, 1));
    this.setStoreOrder(storeId, order);
  }

  deleteStore(id: string): Undo | undefined {
    return this.undoable([this.delete(id, EntityKind.Store)]);
  }

  // ---------- lists ----------

  createList(name: string, kind: ListKind = ListKind.Grocery): string {
    const id = v7();
    this.commit([this.create(id, { type: 'list', value: { name: name.trim(), kind } })]);
    return id;
  }

  renameList(id: string, name: string): void {
    this.commit([this.op(id, { type: 'set_list', value: { type: 'name', value: name.trim() } })]);
  }

  /** Deletes a list together with its contributions and checklist entries. */
  deleteList(id: string): Undo | undefined {
    const db = this.db;
    return this.undoable([
      ...db.contributions.filter((c) => c.list_id === id).map((c) => this.delete(c.id, EntityKind.Contribution)),
      ...db.listEntries.filter((e) => e.list_id === id).map((e) => this.delete(e.id, EntityKind.ListEntry)),
      this.delete(id, EntityKind.List),
    ]);
  }

  // ---------- notes ----------

  /** Saves a note's text (no-op if unchanged). Blank text is stored as null. */
  setNoteBody(listId: string, body: string): void {
    const cur = this.db.lists.find((l) => l.id === listId);
    if (!cur) return;
    const value = body.trim() === '' ? undefined : body;
    if (value !== cur.body) this.commit([this.op(listId, { type: 'set_list', value: { type: 'body', value } })]);
  }

  // ---------- checklists ----------

  addEntry(listId: string, text: string): void {
    this.commit([this.create(v7(), { type: 'list_entry', value: { list_id: listId, text: text.trim(), checked: false } })]);
  }

  setEntryChecked(id: string, checked: boolean): void {
    this.commit([this.op(id, { type: 'set_list_entry', value: { type: 'checked', value: checked } })]);
  }

  setEntryText(id: string, text: string): void {
    this.commit([this.op(id, { type: 'set_list_entry', value: { type: 'text', value: text.trim() } })]);
  }

  deleteEntry(id: string): Undo | undefined {
    return this.undoable([this.delete(id, EntityKind.ListEntry)]);
  }

  /** "Clear checked" for a checklist: deletes its checked entries. */
  clearCheckedEntries(listId: string): Undo | undefined {
    const checked = this.db.listEntries.filter((e) => e.list_id === listId && e.checked);
    return this.undoable(
      checked.map((e) => this.delete(e.id, EntityKind.ListEntry)),
      checked.length,
    );
  }

  // ---------- grocery lists ----------

  /** Adds an item by name to a list (creating the item if needed). Returns the item id. */
  addToList(
    listId: string,
    itemName: string,
    amount: number | undefined,
    unit: string | undefined,
    note?: string,
    categoryId?: string,
  ): string {
    const [itemId, itemOps] = this.resolveItem(itemName, categoryId, unit);
    const contribution: ContributionData = {
      list_id: listId,
      item_id: itemId,
      amount,
      unit: clean(unit),
      note: clean(note),
      purchased: false,
      archived: false,
    };
    this.commit([...itemOps, this.create(v7(), { type: 'contribution', value: contribution })]);
    return itemId;
  }

  private lineContributions(listId: string, itemId: string) {
    return this.db.contributions.filter((c) => c.list_id === listId && c.item_id === itemId && !c.archived);
  }

  private setPurchased(ids: string[], purchased: boolean): Op[] {
    return ids.map((id) => this.op(id, { type: 'set_contribution', value: { type: 'purchased', value: purchased } }));
  }

  /** Changes the amount, unit and note of one contribution; only changed fields become ops. */
  updateContribution(cur: ContributionRow, amount: number | undefined, unit: string | undefined, note?: string): void {
    const set = (value: Extract<OpAction, { type: 'set_contribution' }>['value']) => this.op(cur.id, { type: 'set_contribution', value });
    const ops: Op[] = [];
    if (amount !== (cur.amount ?? undefined)) ops.push(set({ type: 'amount', value: amount }));
    if (clean(unit) !== (cur.unit ?? undefined)) ops.push(set({ type: 'unit', value: clean(unit) }));
    if (clean(note) !== (cur.note ?? undefined)) ops.push(set({ type: 'note', value: clean(note) }));
    this.commit(ops);
  }

  /** Checks off every currently open contribution of the line. */
  checkLine(listId: string, itemId: string): void {
    this.commit(this.setPurchased(this.lineContributions(listId, itemId).filter((c) => !c.purchased).map((c) => c.id), true));
  }

  /** Unchecks the line's purchased (non-archived) contributions. */
  uncheckLine(listId: string, itemId: string): void {
    this.commit(this.setPurchased(this.lineContributions(listId, itemId).filter((c) => c.purchased).map((c) => c.id), false));
  }

  /** Removes a line: deletes all of its active contributions. */
  removeLine(listId: string, itemId: string): Undo | undefined {
    return this.undoable(this.lineContributions(listId, itemId).map((c) => this.delete(c.id, EntityKind.Contribution)));
  }

  /** Archives all purchased contributions of the list. [Undo.count] is the number of lines. */
  clearChecked(listId: string): Undo | undefined {
    const purchased = this.db.contributions.filter((c) => c.list_id === listId && !c.archived && c.purchased);
    return this.undoable(
      purchased.map((c) => this.op(c.id, { type: 'set_contribution', value: { type: 'archived', value: true } })),
      new Set(purchased.map((c) => c.item_id)).size,
    );
  }

  // ---------- meals ----------

  createMeal(name: string, defaultServings: number, notes?: string, url?: string): string {
    const id = v7();
    this.commit([this.create(id, { type: 'meal', value: { name: name.trim(), default_servings: defaultServings, notes: clean(notes), url: clean(url) } })]);
    return id;
  }

  /** Creates a meal with its recipe and ingredients from the editor form. Returns its id. */
  createMealFromDraft(draft: MealDraft): string {
    const id = v7();
    const ops: Op[] = [this.create(id, { type: 'meal', value: mealData(draft) })];
    const resolve = this.itemResolver(ops);
    for (const i of ingredientChanges(emptyDraft(), draft).added) ops.push(this.ingredientCreate(id, resolve(i.name, i.unit), i));
    this.commit(ops);
    return id;
  }

  /**
   * Saves the recipe editor: only the meal fields and ingredient fields that differ between
   * [base] (the form as opened) and [draft] are sent, so concurrent edits to other fields survive.
   */
  saveMealDraft(meal: MealRow, base: MealDraft, draft: MealDraft): void {
    const ops: Op[] = mealChanges(base, draft).map((value) => this.op(meal.id, { type: 'set_meal', value }));
    const resolve = this.itemResolver(ops);
    const existing = new Map((this.db.ingredientsByMeal.get(meal.id) ?? []).map((i) => [i.id, i]));
    const changes = ingredientChanges(base, draft);
    for (const c of changes.changed) {
      const cur = existing.get(c.id);
      if (!cur) continue; // deleted meanwhile
      const set = (value: MealIngredientField) => ops.push(this.op(c.id, { type: 'set_meal_ingredient', value }));
      if (c.name !== undefined) {
        const itemId = resolve(c.name, c.unit ?? cur.unit);
        if (itemId !== cur.item_id) set({ type: 'item_id', value: itemId });
      }
      if ('amount' in c) set({ type: 'amount', value: c.amount });
      if ('unit' in c) set({ type: 'unit', value: c.unit });
      if ('note' in c) set({ type: 'note', value: c.note });
      if ('section' in c) set({ type: 'section', value: c.section });
    }
    for (const id of changes.removed) if (existing.has(id)) ops.push(this.delete(id, EntityKind.MealIngredient));
    for (const i of changes.added) ops.push(this.ingredientCreate(meal.id, resolve(i.name, i.unit), i));
    this.commit(ops);
  }

  /** Like [resolveItem], adding its ops to [ops] and reusing items created earlier in the same batch. */
  private itemResolver(ops: Op[]): (name: string, unit: string | undefined) => string {
    const created = new Map<string, string>();
    return (name, unit) => {
      const key = normalizeName(name);
      const hit = created.get(key);
      if (hit) return hit;
      const [id, itemOps] = this.resolveItem(name, undefined, unit);
      ops.push(...itemOps);
      created.set(key, id);
      return id;
    };
  }

  private ingredientCreate(mealId: string, itemId: string, v: IngredientValues): Op {
    return this.create(v7(), {
      type: 'meal_ingredient',
      value: { meal_id: mealId, item_id: itemId, amount: v.amount, unit: clean(v.unit), note: clean(v.note), section: clean(v.section) },
    });
  }

  /**
   * Deletes a meal and its ingredients. Plan entries that used it keep its name as free text,
   * so the plan still reads correctly.
   */
  deleteMeal(meal: MealRow): Undo | undefined {
    const db = this.db;
    const ops: Op[] = [];
    for (const e of db.planEntries.filter((p) => p.meal_id === meal.id)) {
      if (!clean(e.free_text)) ops.push(this.op(e.id, { type: 'set_plan_entry', value: { type: 'free_text', value: meal.name.slice(0, 200) } }));
      ops.push(this.op(e.id, { type: 'set_plan_entry', value: { type: 'meal_id', value: undefined } }));
    }
    for (const i of db.ingredientsByMeal.get(meal.id) ?? []) ops.push(this.delete(i.id, EntityKind.MealIngredient));
    ops.push(this.delete(meal.id, EntityKind.Meal));
    return this.undoable(ops);
  }

  addIngredient(mealId: string, itemName: string, amount: number | undefined, unit: string | undefined, note?: string): void {
    const [itemId, itemOps] = this.resolveItem(itemName, undefined, unit);
    this.commit([
      ...itemOps,
      this.create(v7(), { type: 'meal_ingredient', value: { meal_id: mealId, item_id: itemId, amount, unit: clean(unit), note: clean(note) } }),
    ]);
  }

  updateIngredient(cur: MealIngredientRow, itemName: string, amount: number | undefined, unit: string | undefined, note?: string): void {
    const [itemId, itemOps] = this.resolveItem(itemName, undefined, unit);
    const set = (value: Extract<OpAction, { type: 'set_meal_ingredient' }>['value']) => this.op(cur.id, { type: 'set_meal_ingredient', value });
    const ops = [...itemOps];
    if (itemId !== cur.item_id) ops.push(set({ type: 'item_id', value: itemId }));
    if (amount !== cur.amount) ops.push(set({ type: 'amount', value: amount }));
    if (clean(unit) !== cur.unit) ops.push(set({ type: 'unit', value: clean(unit) }));
    if (clean(note) !== cur.note) ops.push(set({ type: 'note', value: clean(note) }));
    this.commit(ops);
  }

  deleteIngredient(id: string): Undo | undefined {
    return this.undoable([this.delete(id, EntityKind.MealIngredient)]);
  }

  // ---------- plan ----------

  createPlanEntry(input: PlanEntryInput): string {
    const id = v7();
    this.commit([
      this.create(id, {
        type: 'plan_entry',
        value: {
          date: input.date,
          slot: input.slot,
          owner_user_id: input.ownerUserId,
          meal_id: input.mealId,
          free_text: clean(input.freeText),
          servings: input.servings,
          note: clean(input.note),
        },
      }),
    ]);
    return id;
  }

  updatePlanEntry(cur: PlanEntryRow, input: PlanEntryInput): void {
    const ops: Op[] = [];
    const set = (f: PlanEntryField) => ops.push(this.op(cur.id, { type: 'set_plan_entry', value: f }));
    if (input.date !== cur.date) set({ type: 'date', value: input.date });
    if (input.slot !== cur.slot) set({ type: 'slot', value: input.slot });
    if (input.ownerUserId !== cur.owner_user_id) set({ type: 'owner_user_id', value: input.ownerUserId });
    // The server validates after every op and an entry needs a meal or a free text, so set
    // the new one before clearing the old one.
    const text = clean(input.freeText);
    if (text != null && text !== cur.free_text) set({ type: 'free_text', value: text });
    if (input.mealId != null && input.mealId !== cur.meal_id) set({ type: 'meal_id', value: input.mealId });
    if (text == null && cur.free_text != null) set({ type: 'free_text', value: undefined });
    if (input.mealId == null && cur.meal_id != null) set({ type: 'meal_id', value: undefined });
    if (input.servings !== cur.servings) set({ type: 'servings', value: input.servings });
    if (clean(input.note) !== cur.note) set({ type: 'note', value: clean(input.note) });
    this.commit(ops);
  }

  /** Deletes a plan entry and its contributions that aren't purchased yet. */
  deletePlanEntry(id: string): Undo | undefined {
    return this.undoable([
      ...this.db.contributions.filter((c) => c.plan_entry_id === id && !c.purchased).map((c) => this.delete(c.id, EntityKind.Contribution)),
      this.delete(id, EntityKind.PlanEntry),
    ]);
  }

  /**
   * Creates the chosen contributions on a list. Proposals from plan entries have deterministic
   * IDs; ones for a meal on its own (no plan entry) have fresh IDs.
   */
  addProposalsToList(listId: string, proposals: ProposedContribution[]): void {
    this.commit(
      proposals.map((p) =>
        this.create(p.id, {
          type: 'contribution',
          value: {
            list_id: listId,
            item_id: p.itemId,
            amount: p.amount,
            unit: clean(p.unit),
            plan_entry_id: p.planEntryId || undefined,
            note: clean(p.note),
            purchased: false,
            archived: false,
          },
        }),
      ),
    );
  }

  /** Contributions (by deterministic id) that already exist locally, in any state. */
  existingContributions(ids: string[]): Set<string> {
    return new Set(ids.filter((id) => this.store.get(id)?.type === 'contribution'));
  }

  // ---------- expenses ----------

  createExpense(input: ExpenseInput, kind: ExpenseKind = ExpenseKind.Expense): string {
    const id = v7();
    const data: ExpenseData = {
      description: input.description.trim(),
      amount_minor: input.amountMinor,
      currency: input.currency,
      date: input.date,
      paid_by: input.paidBy,
      split_among: [...new Set(input.splitAmong)],
      category: clean(input.category),
      note: clean(input.note),
      kind,
    };
    const ops = [this.create(id, { type: 'expense', value: data })];
    if (kind !== ExpenseKind.Settlement) for (const l of lineChanges([], input.lines ?? []).added) ops.push(this.lineCreate(id, l));
    this.commit(ops);
    return id;
  }

  /** Records that [from] paid [to] back. Balances treat it like an expense [from] paid for [to]. */
  recordSettlement(from: string, to: string, amountMinor: number, currency: string, date: string): string {
    return this.createExpense(
      { description: SETTLEMENT_DESCRIPTION, amountMinor, currency, date, paidBy: from, splitAmong: [to] },
      ExpenseKind.Settlement,
    );
  }

  /**
   * Sends only the fields that changed, so concurrent edits to other fields survive. Lines are
   * compared with [baseLines], the lines as the dialog opened: one edited, added or removed
   * meanwhile on another device keeps that change unless this edit touched the same field.
   */
  updateExpense(cur: ExpenseRow, input: ExpenseInput, baseLines: readonly ExpenseLineRow[] = []): void {
    const settlement = cur.kind === ExpenseKind.Settlement;
    if (settlement && (input.paidBy !== cur.paid_by || input.splitAmong.join(',') !== cur.split_among.join(','))) {
      // The server validates after every op, and a settlement may never be paid to its own
      // payer. Swapping payer and recipient can't pass through a valid state field by field,
      // so a settlement between different people is replaced instead.
      this.commit([this.delete(cur.id, EntityKind.Expense)]);
      this.createExpense({ ...input, description: cur.description }, ExpenseKind.Settlement);
      return;
    }
    const ops: Op[] = [];
    const set = (f: ExpenseField) => ops.push(this.op(cur.id, { type: 'set_expense', value: f }));
    if (input.description.trim() !== cur.description) set({ type: 'description', value: input.description.trim() });
    if (input.amountMinor !== cur.amount_minor) set({ type: 'amount_minor', value: input.amountMinor });
    if (input.currency !== cur.currency) set({ type: 'currency', value: input.currency });
    if (input.date !== cur.date) set({ type: 'date', value: input.date });
    if (input.paidBy !== cur.paid_by) set({ type: 'paid_by', value: input.paidBy });
    const split = [...new Set(input.splitAmong)];
    if (!sameSet(split, cur.split_among)) set({ type: 'split_among', value: split });
    if (clean(input.category) !== cur.category) set({ type: 'category', value: clean(input.category) });
    if (clean(input.note) !== cur.note) set({ type: 'note', value: clean(input.note) });
    if (!settlement && input.lines) {
      const live = new Set(this.db.linesOf(cur.id).map((l) => l.id));
      const changes = lineChanges(baseLines, input.lines);
      for (const c of changes.changed) {
        if (!live.has(c.id)) continue; // deleted meanwhile
        const setLine = (value: ExpenseLineField) => ops.push(this.op(c.id, { type: 'set_expense_line', value }));
        if (c.name !== undefined) setLine({ type: 'name', value: c.name });
        if (c.amount_minor !== undefined) setLine({ type: 'amount_minor', value: c.amount_minor });
        if (c.split_among !== undefined) setLine({ type: 'split_among', value: c.split_among });
        if (c.position !== undefined) setLine({ type: 'position', value: c.position });
      }
      for (const id of changes.removed) if (live.has(id)) ops.push(this.delete(id, EntityKind.ExpenseLine));
      for (const l of changes.added) ops.push(this.lineCreate(cur.id, l));
    }
    this.commit(ops);
  }

  private lineCreate(expenseId: string, l: LineValues): Op {
    return this.create(v7(), { type: 'expense_line', value: { expense_id: expenseId, ...l } });
  }

  /** Deletes an expense and its lines in one batch; undo brings back the expense first, then its lines. */
  deleteExpense(id: string): Undo | undefined {
    const ops = this.db.linesOf(id).map((l) => this.delete(l.id, EntityKind.ExpenseLine));
    ops.push(this.delete(id, EntityKind.Expense));
    return this.undoable(ops);
  }
}
