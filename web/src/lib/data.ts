import { ListKind } from './api/tasky-api';
import { CategoryIndex } from './domain/categories';
import type {
  CategoryRow,
  ContributionRow,
  ExpenseRow,
  ItemRow,
  ListEntryRow,
  ListRow,
  MealIngredientRow,
  MealRow,
  PlanEntryRow,
  StoreRow,
} from './domain/rows';
import type { LocalStore } from './sync/localStore';
import { normalizeName } from './sync/opApplier';

export const DEFAULT_LIST_NAME = 'Groceries';

/** Everything the UI reads, derived from the store's visible state. Rebuilt when the store changes. */
export interface Snapshot {
  items: Map<string, ItemRow>;
  itemsByName: Map<string, ItemRow>;
  /** Items sorted by name, for suggestions. */
  itemList: ItemRow[];
  categories: CategoryIndex;
  stores: StoreRow[];
  /** "Groceries" first, then by name. */
  lists: ListRow[];
  listEntries: ListEntryRow[];
  contributions: ContributionRow[];
  /** By name. */
  meals: MealRow[];
  mealsById: Map<string, MealRow>;
  ingredientsByMeal: Map<string, MealIngredientRow[]>;
  planEntries: PlanEntryRow[];
  /** Newest first (by date, then creation). */
  expenses: ExpenseRow[];
}

export const listKind = (l: ListRow): ListKind => l.kind ?? ListKind.Grocery;

const byText = (a: string, b: string) => a.toLowerCase().localeCompare(b.toLowerCase());

function push<T>(map: Map<string, T[]>, key: string, value: T) {
  const list = map.get(key);
  if (list) list.push(value);
  else map.set(key, [value]);
}

function build(store: LocalStore): Snapshot {
  const items = new Map<string, ItemRow>();
  const categories: CategoryRow[] = [];
  const stores: StoreRow[] = [];
  const lists: ListRow[] = [];
  const listEntries: ListEntryRow[] = [];
  const contributions: ContributionRow[] = [];
  const meals: MealRow[] = [];
  const ingredients: MealIngredientRow[] = [];
  const planEntries: PlanEntryRow[] = [];
  const expenses: ExpenseRow[] = [];
  for (const [id, d] of store.entries()) {
    switch (d.type) {
      case 'item':
        items.set(id, { ...d.value, id });
        break;
      case 'category':
        categories.push({ ...d.value, id });
        break;
      case 'store':
        stores.push({ ...d.value, id });
        break;
      case 'list':
        lists.push({ ...d.value, id });
        break;
      case 'list_entry':
        listEntries.push({ ...d.value, id });
        break;
      case 'contribution':
        contributions.push({ ...d.value, id });
        break;
      case 'meal':
        meals.push({ ...d.value, id });
        break;
      case 'meal_ingredient':
        ingredients.push({ ...d.value, id });
        break;
      case 'plan_entry':
        planEntries.push({ ...d.value, id });
        break;
      case 'expense':
        expenses.push({ ...d.value, id });
        break;
    }
  }
  const itemList = [...items.values()].sort((a, b) => byText(a.name, b.name));
  const itemsByName = new Map<string, ItemRow>();
  for (const i of itemList) if (!itemsByName.has(normalizeName(i.name))) itemsByName.set(normalizeName(i.name), i);
  const ingredientsByMeal = new Map<string, MealIngredientRow[]>();
  for (const i of ingredients.sort((a, b) => (a.id < b.id ? -1 : 1))) push(ingredientsByMeal, i.meal_id, i);
  meals.sort((a, b) => byText(a.name, b.name));
  return {
    items,
    itemsByName,
    itemList,
    categories: new CategoryIndex(categories),
    stores: stores.sort((a, b) => byText(a.name, b.name)),
    lists: lists.sort(
      (a, b) =>
        Number(a.name.toLowerCase() !== DEFAULT_LIST_NAME.toLowerCase()) - Number(b.name.toLowerCase() !== DEFAULT_LIST_NAME.toLowerCase()) ||
        byText(a.name, b.name),
    ),
    listEntries: listEntries.sort((a, b) => (a.id < b.id ? -1 : 1)),
    contributions,
    meals,
    mealsById: new Map(meals.map((m) => [m.id, m])),
    ingredientsByMeal,
    planEntries,
    expenses: expenses.sort((a, b) => (a.date < b.date ? 1 : a.date > b.date ? -1 : a.id < b.id ? 1 : -1)),
  };
}

const cache = new WeakMap<LocalStore, { revision: number; snapshot: Snapshot }>();

/** The store's current snapshot, built at most once per change. */
export function snapshot(store: LocalStore): Snapshot {
  const hit = cache.get(store);
  if (hit && hit.revision === store.revision) return hit.snapshot;
  const s = build(store);
  cache.set(store, { revision: store.revision, snapshot: s });
  return s;
}
