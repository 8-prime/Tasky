import { CategoryIndex } from './categories';
import type { CategoryRow, ContributionRow, ItemRow, StoreRow } from './rows';
import { sum, type Quantity } from './units';

/** One line of a list: an item and all of its active contributions on that list. */
export interface ListLine {
  itemId: string;
  name: string;
  /** Undefined when the item has no category ("Other"). */
  category: CategoryRow | undefined;
  /** True when [category] was guessed from the name rather than picked by hand. */
  automaticCategory: boolean;
  /** Summed amounts of the open (unpurchased) contributions. */
  open: Quantity[];
  /** True when every contribution is purchased. */
  checked: boolean;
  /** Users who checked off contributions of this line. */
  checkedBy: string[];
  contributions: ContributionRow[];
  /** Notes of open contributions, for display. */
  notes: string[];
}

/** Open lines of one category; [category] is undefined for "Other". */
export interface CategoryGroup {
  category: CategoryRow | undefined;
  lines: ListLine[];
}

const compareText = (a: string, b: string) => {
  const x = a.toLowerCase();
  const y = b.toLowerCase();
  return x < y ? -1 : x > y ? 1 : 0;
};
const compareId = (a: string, b: string) => (a < b ? -1 : a > b ? 1 : 0);

/**
 * Builds the lines of one list from its contributions (docs/API.md "Shopping list semantics").
 * Archived contributions are ignored. Contributions whose item is unknown are skipped.
 * Lines are sorted along [store]'s layout (the default category order without one):
 * unchecked first, then by category rank ("Other" last), then name.
 */
export function lines(
  contributions: ContributionRow[],
  items: Map<string, ItemRow>,
  categories: CategoryIndex = new CategoryIndex([]),
  store?: StoreRow,
): ListLine[] {
  const rank = new Map(categories.ordered(store).map((c, i) => [c.id, i]));
  const byItem = new Map<string, ContributionRow[]>();
  for (const c of contributions) {
    if (c.archived) continue;
    const list = byItem.get(c.item_id);
    if (list) list.push(c);
    else byItem.set(c.item_id, [c]);
  }
  const out: ListLine[] = [];
  for (const [itemId, cs] of byItem) {
    const item = items.get(itemId);
    if (!item) continue;
    const open = cs.filter((c) => !c.purchased);
    const category = categories.of(item);
    out.push({
      itemId,
      name: item.name,
      category: category.category,
      automaticCategory: category.automatic,
      open: sum(open.map((c) => [c.amount, c.unit])),
      checked: open.length === 0,
      checkedBy: [...new Set(cs.filter((c) => c.purchased && c.purchased_by).map((c) => c.purchased_by!))],
      contributions: [...cs].sort((a, b) => compareId(a.id, b.id)),
      notes: [...new Set(open.map((c) => c.note?.trim() ?? '').filter((n) => n !== ''))],
    });
  }
  const catRank = (l: ListLine) => (l.category ? (rank.get(l.category.id) ?? Number.MAX_SAFE_INTEGER) : Number.MAX_SAFE_INTEGER);
  return out.sort(
    (a, b) =>
      Number(a.checked) - Number(b.checked) ||
      catRank(a) - catRank(b) ||
      compareText(a.name, b.name) ||
      compareId(a.itemId, b.itemId),
  );
}

export function openIds(line: ListLine): string[] {
  return line.contributions.filter((c) => !c.purchased).map((c) => c.id);
}

export function purchasedIds(line: ListLine): string[] {
  return line.contributions.filter((c) => c.purchased).map((c) => c.id);
}

/** Open lines grouped by category, keeping the order of [lines]. */
export function groups(all: ListLine[]): CategoryGroup[] {
  const out = new Map<string, CategoryGroup>();
  for (const l of all) {
    if (l.checked) continue;
    const key = l.category?.id ?? '';
    const g = out.get(key);
    if (g) g.lines.push(l);
    else out.set(key, { category: l.category, lines: [l] });
  }
  return [...out.values()];
}
