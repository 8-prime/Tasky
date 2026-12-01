import { Diet, RecipeDifficulty } from '../api/tasky-api';
import { addDays } from './dates';
import type { ItemRow, MealIngredientRow, MealRow, PlanEntryRow } from './rows';

/**
 * Filtering and sorting the meal catalog. The exact rules are documented in
 * docs/fixtures/README.md and checked against docs/fixtures/meal-filter.json, which the
 * Android app runs too, so both apps show the same meals in the same order.
 */

export type MealSort = 'name' | 'recent' | 'last_cooked' | 'quickest';
export type MealHistory = 'not_2w' | 'not_4w' | 'not_8w' | 'never';

export const TIME_LIMITS = [20, 30, 45, 60] as const;
export const HISTORY_WEEKS: Record<Exclude<MealHistory, 'never'>, number> = { not_2w: 2, not_4w: 4, not_8w: 8 };
export const DIETS: Diet[] = [Diet.Vegetarian, Diet.Vegan, Diet.Pescatarian, Diet.GlutenFree, Diet.DairyFree];
export const DIFFICULTIES: RecipeDifficulty[] = [RecipeDifficulty.Easy, RecipeDifficulty.Medium, RecipeDifficulty.Hard];

export interface MealFilter {
  /** Words that must each appear in the meal name or an ingredient's item name. */
  query: string;
  /** Item ids the meal must all contain. */
  include: string[];
  /** Item ids the meal must contain none of. */
  exclude: string[];
  /** Total time (prep + cook) at most this many minutes. */
  maxMinutes?: number;
  difficulty: RecipeDifficulty[];
  course: string[];
  cuisine: string[];
  diets: Diet[];
  tags: string[];
  history?: MealHistory;
  sort: MealSort;
}

export const EMPTY_FILTER: MealFilter = {
  query: '',
  include: [],
  exclude: [],
  difficulty: [],
  course: [],
  cuisine: [],
  diets: [],
  tags: [],
  sort: 'name',
};

/** Everything filtering needs besides the meals. */
export interface MealContext {
  ingredientsByMeal: Map<string, MealIngredientRow[]>;
  items: Map<string, ItemRow>;
  planEntries: PlanEntryRow[];
  /** `YYYY-MM-DD`; plan entries after it don't count as cooked. */
  today: string;
}

/** For matching text: no diacritics, lower case, inner whitespace collapsed, trimmed. */
export function fold(s: string): string {
  return s.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase().replace(/\s+/g, ' ').trim();
}

/** Plain code-unit comparison, so the order is the same everywhere (no locale collation). */
function cmp(a: string, b: string): number {
  return a < b ? -1 : a > b ? 1 : 0;
}

/** Prep + cook minutes, or undefined when neither is set. */
export function totalMinutes(m: MealRow): number | undefined {
  if (m.prep_minutes == null && m.cook_minutes == null) return undefined;
  return (m.prep_minutes ?? 0) + (m.cook_minutes ?? 0);
}

/** The diets a meal counts as: vegan meals are vegetarian, vegetarian ones pescatarian. */
export function effectiveDiets(m: MealRow): Set<Diet> {
  const out = new Set(m.diets ?? []);
  if (out.has(Diet.Vegan)) out.add(Diet.Vegetarian);
  if (out.has(Diet.Vegetarian)) out.add(Diet.Pescatarian);
  return out;
}

/** Creation time in ms from a UUIDv7 id, or undefined for other ids. */
export function createdAt(id: string): number | undefined {
  const hex = id.replace(/-/g, '');
  if (hex.length !== 32 || hex[12] !== '7' || !/^[0-9a-f]+$/i.test(hex)) return undefined;
  return parseInt(hex.slice(0, 12), 16);
}

/** The latest date ≤ today each meal was planned on ("cooked"). */
export function lastCooked(planEntries: PlanEntryRow[], today: string): Map<string, string> {
  const out = new Map<string, string>();
  for (const e of planEntries) {
    if (!e.meal_id || e.date > today) continue;
    const cur = out.get(e.meal_id);
    if (!cur || e.date > cur) out.set(e.meal_id, e.date);
  }
  return out;
}

function matchesAny(values: string[] | undefined, wanted: string[]): boolean {
  if (wanted.length === 0) return true;
  const have = new Set((values ?? []).map(fold));
  return wanted.some((w) => have.has(fold(w)));
}

/** The meals passing [f], sorted by [f.sort]. */
export function filterMeals(meals: MealRow[], f: MealFilter, ctx: MealContext): MealRow[] {
  const cooked = lastCooked(ctx.planEntries, ctx.today);
  const words = fold(f.query).split(' ').filter(Boolean);
  const ingredientItems = (m: MealRow) => (ctx.ingredientsByMeal.get(m.id) ?? []).map((i) => i.item_id);

  const out = meals.filter((m) => {
    const itemIds = ingredientItems(m);
    if (words.length) {
      // Every word must appear in the name or in some ingredient's name.
      const names = [m.name, ...itemIds.map((id) => ctx.items.get(id)?.name ?? '')].map(fold);
      if (!words.every((w) => names.some((n) => n.includes(w)))) return false;
    }
    if (f.include.length || f.exclude.length) {
      const have = new Set(itemIds);
      if (!f.include.every((id) => have.has(id))) return false;
      if (f.exclude.some((id) => have.has(id))) return false;
    }
    if (f.maxMinutes != null) {
      const t = totalMinutes(m);
      if (t == null || t > f.maxMinutes) return false;
    }
    if (f.difficulty.length && (m.difficulty == null || !f.difficulty.includes(m.difficulty))) return false;
    if (!matchesAny(m.course, f.course)) return false;
    if (!matchesAny(m.cuisine ? [m.cuisine] : [], f.cuisine)) return false;
    if (!matchesAny(m.tags, f.tags)) return false;
    if (f.diets.length) {
      const d = effectiveDiets(m);
      if (!f.diets.some((x) => d.has(x))) return false;
    }
    if (f.history) {
      const last = cooked.get(m.id);
      if (f.history === 'never') {
        if (last) return false;
      } else if (last && last > addDays(ctx.today, -7 * HISTORY_WEEKS[f.history])) return false;
    }
    return true;
  });

  const byName = (a: MealRow, b: MealRow) => cmp(fold(a.name), fold(b.name)) || cmp(a.id, b.id);
  /** Undefined values last, then [byName]. */
  const by = <T extends number | string>(key: (m: MealRow) => T | undefined, desc: boolean) => (a: MealRow, b: MealRow) => {
    const x = key(a);
    const y = key(b);
    if (x == null || y == null) return x == null && y == null ? byName(a, b) : x == null ? 1 : -1;
    const c = x < y ? -1 : x > y ? 1 : 0;
    return (desc ? -c : c) || byName(a, b);
  };
  switch (f.sort) {
    case 'recent':
      return out.sort(by((m) => createdAt(m.id), true));
    case 'last_cooked':
      return out.sort(by((m) => cooked.get(m.id), true));
    case 'quickest':
      return out.sort(by(totalMinutes, false));
    default:
      return out.sort(byName);
  }
}

export interface FilterOptions {
  course: string[];
  cuisine: string[];
  tags: string[];
}

/**
 * Course, cuisine and tag values present in the catalog, each once (ignoring case and
 * diacritics, keeping the most common spelling), sorted.
 */
export function filterOptions(meals: MealRow[]): FilterOptions {
  const collect = (pick: (m: MealRow) => string[]) => {
    const counts = new Map<string, Map<string, number>>();
    for (const m of meals) {
      for (const raw of pick(m)) {
        const v = raw.trim();
        if (!v) continue;
        const key = fold(v);
        const spellings = counts.get(key) ?? new Map<string, number>();
        spellings.set(v, (spellings.get(v) ?? 0) + 1);
        counts.set(key, spellings);
      }
    }
    return [...counts.values()]
      .map((s) => [...s.entries()].sort((a, b) => b[1] - a[1] || cmp(a[0], b[0]))[0][0])
      .sort((a, b) => cmp(fold(a), fold(b)));
  };
  return {
    course: collect((m) => m.course ?? []),
    cuisine: collect((m) => (m.cuisine ? [m.cuisine] : [])),
    tags: collect((m) => m.tags ?? []),
  };
}

/** How many filters are active (not counting the search text and sort). */
export function activeFilterCount(f: MealFilter): number {
  return (
    f.include.length +
    f.exclude.length +
    (f.maxMinutes != null ? 1 : 0) +
    f.difficulty.length +
    f.course.length +
    f.cuisine.length +
    f.diets.length +
    f.tags.length +
    (f.history ? 1 : 0)
  );
}

// ---------- URL query ----------

const SORTS: MealSort[] = ['name', 'recent', 'last_cooked', 'quickest'];
const HISTORIES: MealHistory[] = ['not_2w', 'not_4w', 'not_8w', 'never'];

/**
 * The filter as URL query parameters: `q`, repeated `with`/`without` (item ids), `time`,
 * `difficulty`, `course`, `cuisine`, `diet`, `tag`, `history` and `sort` (left out for name).
 */
export function filterToQuery(f: MealFilter): URLSearchParams {
  const p = new URLSearchParams();
  if (f.query.trim()) p.set('q', f.query);
  for (const v of f.include) p.append('with', v);
  for (const v of f.exclude) p.append('without', v);
  if (f.maxMinutes != null) p.set('time', String(f.maxMinutes));
  for (const v of f.difficulty) p.append('difficulty', v);
  for (const v of f.course) p.append('course', v);
  for (const v of f.cuisine) p.append('cuisine', v);
  for (const v of f.diets) p.append('diet', v);
  for (const v of f.tags) p.append('tag', v);
  if (f.history) p.set('history', f.history);
  if (f.sort !== 'name') p.set('sort', f.sort);
  return p;
}

/** Reads [filterToQuery]'s format, ignoring unknown or invalid values. */
export function filterFromQuery(p: URLSearchParams): MealFilter {
  const uniq = (xs: string[]) => [...new Set(xs.filter((x) => x.trim() !== ''))];
  const time = Number(p.get('time'));
  const sort = p.get('sort') as MealSort;
  const history = p.get('history') as MealHistory;
  return {
    query: p.get('q') ?? '',
    include: uniq(p.getAll('with')),
    exclude: uniq(p.getAll('without')),
    maxMinutes: (TIME_LIMITS as readonly number[]).includes(time) ? time : undefined,
    difficulty: uniq(p.getAll('difficulty')).filter((d): d is RecipeDifficulty => (DIFFICULTIES as string[]).includes(d)),
    course: uniq(p.getAll('course')),
    cuisine: uniq(p.getAll('cuisine')),
    diets: uniq(p.getAll('diet')).filter((d): d is Diet => (DIETS as string[]).includes(d)),
    tags: uniq(p.getAll('tag')),
    history: HISTORIES.includes(history) ? history : undefined,
    sort: SORTS.includes(sort) ? sort : 'name',
  };
}

// ---------- labels ----------

export const DIET_LABELS: Record<Diet, string> = {
  [Diet.Vegetarian]: 'Vegetarian',
  [Diet.Vegan]: 'Vegan',
  [Diet.Pescatarian]: 'Pescatarian',
  [Diet.GlutenFree]: 'Gluten-free',
  [Diet.DairyFree]: 'Dairy-free',
};

export const DIFFICULTY_LABELS: Record<RecipeDifficulty, string> = {
  [RecipeDifficulty.Easy]: 'Easy',
  [RecipeDifficulty.Medium]: 'Medium',
  [RecipeDifficulty.Hard]: 'Hard',
};

export const HISTORY_LABELS: Record<MealHistory, string> = {
  not_2w: 'Not cooked in 2 weeks',
  not_4w: 'Not cooked in 4 weeks',
  not_8w: 'Not cooked in 8 weeks',
  never: 'Never cooked',
};

export const SORT_LABELS: Record<MealSort, string> = {
  name: 'Name',
  recent: 'Recently added',
  last_cooked: 'Last cooked',
  quickest: 'Quickest',
};

/** "45 min", "1 h 30 min". */
export function formatMinutes(min: number): string {
  if (min < 60) return `${min} min`;
  const h = Math.floor(min / 60);
  const m = min % 60;
  return m ? `${h} h ${m} min` : `${h} h`;
}
