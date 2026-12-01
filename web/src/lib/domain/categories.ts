import { keyFor } from './categorizer';
import type { CategoryRow, ItemRow, StoreRow } from './rows';

/** Same keys and order as `BUILTIN_CATEGORIES` in `server/crates/tasky-api`. */
export const BUILTIN_KEYS = [
  'produce', 'bakery', 'meat_fish', 'dairy', 'chilled', 'breakfast', 'coffee_tea', 'pasta_rice', 'baking',
  'canned', 'condiments', 'international', 'snacks', 'drinks', 'frozen', 'household', 'personal_care',
  'baby', 'pets',
];

/** The category an item ends up in, and whether it was guessed from the name. */
export interface ItemCategory {
  category: CategoryRow | undefined;
  automatic: boolean;
}

function compareText(a: string, b: string): number {
  const x = a.toLowerCase();
  const y = b.toLowerCase();
  return x < y ? -1 : x > y ? 1 : 0;
}

/** Built-in categories in supermarket order, then the household's own by name. */
export function defaultOrder(a: CategoryRow, b: CategoryRow): number {
  const rank = (c: CategoryRow) => {
    const i = c.key == null ? -1 : BUILTIN_KEYS.indexOf(c.key);
    return i < 0 ? Number.MAX_SAFE_INTEGER : i;
  };
  return rank(a) - rank(b) || compareText(a.name, b.name) || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
}

/**
 * The household's categories, for looking up an item's category and sorting categories
 * (docs/API.md, "Categories").
 */
export class CategoryIndex {
  readonly all: CategoryRow[];
  private readonly byId: Map<string, CategoryRow>;
  private readonly byKey = new Map<string, CategoryRow>();

  constructor(categories: CategoryRow[]) {
    this.all = [...categories].sort(defaultOrder);
    this.byId = new Map(categories.map((c) => [c.id, c]));
    for (const c of this.all) if (c.key != null && !this.byKey.has(c.key)) this.byKey.set(c.key, c);
  }

  get(id: string | undefined): CategoryRow | undefined {
    return id == null ? undefined : this.byId.get(id);
  }

  /** The automatic category for a name: the built-in category the categorizer picks, if it still exists. */
  automatic(name: string): CategoryRow | undefined {
    const key = keyFor(name);
    return key == null ? undefined : this.byKey.get(key);
  }

  /**
   * A category set by hand wins. If there is none, or it was deleted, the item's name decides.
   * Undefined when nothing matches ("Other").
   */
  of(item: ItemRow): ItemCategory {
    const picked = this.get(item.category_id);
    if (picked) return { category: picked, automatic: false };
    return { category: this.automatic(item.name), automatic: true };
  }

  /**
   * Categories in the order to walk through [store]: the ones its layout lists, then the rest
   * in the default order. Without a store, the default order.
   */
  ordered(store: StoreRow | undefined): CategoryRow[] {
    if (!store) return this.all;
    const seen = new Set<string>();
    const listed: CategoryRow[] = [];
    for (const id of store.category_order) {
      const c = this.byId.get(id);
      if (c && !seen.has(c.id)) {
        seen.add(c.id);
        listed.push(c);
      }
    }
    return [...listed, ...this.all.filter((c) => !seen.has(c.id))];
  }
}
