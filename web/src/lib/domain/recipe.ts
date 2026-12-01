import type { Diet, MealData, MealField, RecipeDifficulty, RecipeStep } from '../api/tasky-api';
import { formatAmount, formatQuantity, number, parseAmount, sum } from './units';
import type { ItemRow, MealIngredientRow, MealRow } from './rows';

/** Suggested courses (docs/API.md). */
export const COURSE_SUGGESTIONS = ['Main', 'Side', 'Dessert', 'Breakfast', 'Soup', 'Salad', 'Snack', 'Baking', 'Drink'];

// Server limits (docs/API.md, "Recipes").
export const MAX_STEPS = 200;
export const MAX_STEP_TEXT = 5000;
export const MAX_SECTION = 200;
export const MAX_MINUTES = 100000;
export const MAX_LABELS = 50;
export const MAX_LABEL = 64;

// ---------- sections ----------

export interface Section<T> {
  /** Undefined for the part without a heading. */
  title: string | undefined;
  items: T[];
}

/** Ingredients grouped by section, in order of each section's first appearance. */
export function groupBySection<T extends { section?: string }>(list: T[]): Section<T>[] {
  const out: Section<T>[] = [];
  for (const x of list) {
    const title = x.section?.trim() || undefined;
    let g = out.find((s) => s.title === title);
    if (!g) out.push((g = { title, items: [] }));
    g.items.push(x);
  }
  return out;
}

/** Steps split where the section changes, keeping their order. [index] is the step's 0-based number. */
export function stepRuns(steps: RecipeStep[]): Section<{ step: RecipeStep; index: number }>[] {
  const out: Section<{ step: RecipeStep; index: number }>[] = [];
  steps.forEach((step, index) => {
    const title = step.section?.trim() || undefined;
    const last = out[out.length - 1];
    if (last && last.title === title) last.items.push({ step, index });
    else out.push({ title, items: [{ step, index }] });
  });
  return out;
}

// ---------- scaling ----------

/** An ingredient amount scaled by [factor] for display: `300 g` × 5 → `1.5 kg`, `2` → `4`. */
export function scaledAmount(amount: number | undefined, unit: string | undefined, factor: number): string {
  if (amount == null) return unit?.trim() ?? '';
  const scaled = amount * factor;
  const [q] = sum([[scaled, unit]]);
  return q.dimension.kind === 'mass' || q.dimension.kind === 'volume' ? formatQuantity(q) : formatAmount(scaled, unit);
}

// ---------- pasting ----------

/** A trailing-colon line like "For the sauce:" names the section of the lines after it. */
function heading(line: string): string | undefined {
  const m = /^(.{1,80}?):$/.exec(line);
  return m && !/^\d/.test(m[1]) ? m[1].trim() : undefined;
}

const STEP_NUMBER = /^(?:(?:step|schritt)\s*\d+\s*[:.)-]?|\d+\s*[.):]|[-–•*·]|\(\d+\))\s*/i;

/**
 * Splits pasted text into steps: one per non-blank line, leading numbering ("1.", "Step 2:",
 * bullets) removed. A line ending with ":" becomes the section of the steps after it.
 */
export function splitSteps(text: string, section?: string): RecipeStep[] {
  const out: RecipeStep[] = [];
  let current = section?.trim() || undefined;
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim();
    if (!line) continue;
    const h = heading(line);
    if (h) {
      current = h;
      continue;
    }
    const t = line.replace(STEP_NUMBER, '').trim();
    if (t) out.push({ text: t, section: current });
  }
  return out;
}

const UNIT_ALIASES: Record<string, string> = {
  g: 'g',
  gr: 'g',
  gram: 'g',
  grams: 'g',
  gramm: 'g',
  kg: 'kg',
  kilo: 'kg',
  kilos: 'kg',
  kilogram: 'kg',
  kilograms: 'kg',
  ml: 'ml',
  milliliter: 'ml',
  milliliters: 'ml',
  millilitre: 'ml',
  millilitres: 'ml',
  l: 'l',
  liter: 'l',
  liters: 'l',
  litre: 'l',
  litres: 'l',
  tsp: 'tsp',
  teaspoon: 'tsp',
  teaspoons: 'tsp',
  tl: 'tsp',
  tbsp: 'tbsp',
  tablespoon: 'tbsp',
  tablespoons: 'tbsp',
  el: 'tbsp',
  pcs: 'pcs',
  pc: 'pcs',
  piece: 'pcs',
  pieces: 'pcs',
  stk: 'pcs',
  stück: 'pcs',
};

/** Units kept as written (other units are free text in Tasky). */
const OTHER_UNITS = new Set([
  'cup',
  'cups',
  'can',
  'cans',
  'clove',
  'cloves',
  'pinch',
  'pinches',
  'bunch',
  'bunches',
  'slice',
  'slices',
  'pack',
  'packs',
  'package',
  'packages',
  'handful',
  'handfuls',
  'sprig',
  'sprigs',
  'jar',
  'jars',
  'stick',
  'sticks',
  'dash',
  'prise',
  'bund',
  'dose',
  'dosen',
  'zehe',
  'zehen',
  'packung',
  'päckchen',
  'scheibe',
  'scheiben',
  'becher',
]);

const FRACTIONS: Record<string, number> = { '½': 0.5, '¼': 0.25, '¾': 0.75, '⅓': 1 / 3, '⅔': 2 / 3, '⅛': 0.125 };

/** "1", "1.5", "1,5", "1/2", "1 1/2", "1½", "½", optionally a range "2-3" (the upper end counts). */
const AMOUNT = /^(\d+\s+\d+\/\d+|\d+\/\d+|(?:\d+(?:[.,]\d+)?)?\s*[½¼¾⅓⅔⅛]?)(?:\s*[-–]\s*((?:\d+(?:[.,]\d+)?)\s*[½¼¾⅓⅔⅛]?|\d+\/\d+))?(?=\s|[a-zA-Zäöüß]|$)/;

function amountValue(s: string): number | undefined {
  const t = s.trim();
  if (!t) return undefined;
  let m = /^(\d+)\s+(\d+)\/(\d+)$/.exec(t);
  if (m) return Number(m[1]) + Number(m[2]) / Number(m[3]);
  m = /^(\d+)\/(\d+)$/.exec(t);
  if (m) return Number(m[2]) === 0 ? undefined : Number(m[1]) / Number(m[2]);
  m = /^(\d+(?:[.,]\d+)?)?\s*([½¼¾⅓⅔⅛])?$/.exec(t);
  if (!m || (!m[1] && !m[2])) return undefined;
  const whole = m[1] ? parseAmount(m[1]) : 0;
  return whole == null ? undefined : whole + (m[2] ? FRACTIONS[m[2]] : 0);
}

export interface ParsedIngredient {
  name: string;
  amount?: number;
  unit?: string;
  note?: string;
  section?: string;
}

/**
 * Reads a line like "200 g flour", "1 1/2 cups milk, warm", "2 cloves garlic (crushed)" or
 * "Salt". Text after the first comma or in parentheses becomes the note.
 */
export function parseIngredientLine(line: string): ParsedIngredient | undefined {
  let rest = line.trim().replace(/^(?:[-–•*·]|\d+[.)](?=\s))\s*/, '');
  if (!rest) return undefined;
  let amount: number | undefined;
  let unit: string | undefined;
  const m = AMOUNT.exec(rest);
  if (m && m[0].trim()) {
    const value = amountValue(m[2] ?? m[1]);
    if (value != null) {
      amount = Math.round(value * 1000) / 1000;
      rest = rest.slice(m[0].length).trim();
      const u = /^([a-zA-ZäöüÄÖÜß]+)\.?(?:\s+(?:of\s+)?|$)/.exec(rest);
      if (u) {
        const lower = u[1].toLowerCase();
        const code = UNIT_ALIASES[lower];
        if (code) {
          unit = code;
          rest = rest.slice(u[0].length).trim();
        } else if (OTHER_UNITS.has(lower) && rest.length > u[0].length) {
          unit = u[1];
          rest = rest.slice(u[0].length).trim();
        }
      }
    }
  }
  let note: string | undefined;
  const paren = /\s*\(([^)]*)\)\s*/.exec(rest);
  if (paren) {
    note = paren[1].trim() || undefined;
    rest = (rest.slice(0, paren.index) + ' ' + rest.slice(paren.index + paren[0].length)).trim();
  }
  const comma = rest.indexOf(',');
  if (comma > 0) {
    const after = rest.slice(comma + 1).trim();
    note = [after, note].filter(Boolean).join(', ') || undefined;
    rest = rest.slice(0, comma).trim();
  }
  const name = rest.replace(/\s+/g, ' ').trim();
  if (!name) return undefined;
  return { name: name.slice(0, 200), amount, unit, note };
}

/** One ingredient per non-blank line; "Dough:" lines set the section of the lines after them. */
export function splitIngredients(text: string, section?: string): ParsedIngredient[] {
  const out: ParsedIngredient[] = [];
  let current = section?.trim() || undefined;
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim();
    if (!line) continue;
    const h = heading(line);
    if (h) {
      current = h;
      continue;
    }
    const p = parseIngredientLine(line);
    if (p) out.push({ ...p, section: current });
  }
  return out;
}

// ---------- editor drafts ----------

export interface StepDraft {
  /** Stable key for the UI while reordering. */
  key: string;
  text: string;
  section: string;
}

export interface IngredientDraft {
  key: string;
  /** The stored ingredient, or undefined for a new one. */
  id?: string;
  name: string;
  amount: string;
  unit: string;
  note: string;
  section: string;
}

/** The recipe editor's form: text as typed, turned into data when saving. */
export interface MealDraft {
  name: string;
  servings: string;
  prep: string;
  cook: string;
  imageUrl: string;
  url: string;
  notes: string;
  tags: string[];
  course: string[];
  cuisine: string;
  diets: Diet[];
  difficulty: RecipeDifficulty | undefined;
  steps: StepDraft[];
  ingredients: IngredientDraft[];
}

let keySeq = 0;
export const newKey = () => `k${++keySeq}`;

export function emptyDraft(): MealDraft {
  return {
    name: '',
    servings: '2',
    prep: '',
    cook: '',
    imageUrl: '',
    url: '',
    notes: '',
    tags: [],
    course: [],
    cuisine: '',
    diets: [],
    difficulty: undefined,
    steps: [],
    ingredients: [],
  };
}

export function draftFromMeal(meal: MealRow, ingredients: MealIngredientRow[], items: Map<string, ItemRow>): MealDraft {
  return {
    name: meal.name,
    servings: String(meal.default_servings),
    prep: meal.prep_minutes == null ? '' : String(meal.prep_minutes),
    cook: meal.cook_minutes == null ? '' : String(meal.cook_minutes),
    imageUrl: meal.image_url ?? '',
    url: meal.url ?? '',
    notes: meal.notes ?? '',
    tags: [...(meal.tags ?? [])],
    course: [...(meal.course ?? [])],
    cuisine: meal.cuisine ?? '',
    diets: [...(meal.diets ?? [])],
    difficulty: meal.difficulty,
    steps: (meal.steps ?? []).map((s) => ({ key: newKey(), text: s.text, section: s.section ?? '' })),
    ingredients: ingredients.map((i) => ({
      key: newKey(),
      id: i.id,
      name: items.get(i.item_id)?.name ?? '',
      amount: i.amount == null ? '' : number(i.amount),
      unit: i.unit ?? '',
      note: i.note ?? '',
      section: i.section ?? '',
    })),
  };
}

const clean = (s: string) => s.trim() || undefined;
const minutes = (s: string) => (s.trim() === '' ? undefined : Number(s.trim()));
const labels = (xs: string[]) => {
  const seen = new Set<string>();
  const out: string[] = [];
  for (const x of xs) {
    const t = x.trim().slice(0, MAX_LABEL);
    if (t && !seen.has(t.toLowerCase())) {
      seen.add(t.toLowerCase());
      out.push(t);
    }
  }
  return out;
};

export interface DraftErrors {
  name?: string;
  servings?: string;
  prep?: string;
  cook?: string;
  steps?: string;
  /** Ingredient keys with an unreadable amount or no name. */
  ingredients: Set<string>;
}

export function validateDraft(d: MealDraft): DraftErrors {
  const e: DraftErrors = { ingredients: new Set() };
  if (!d.name.trim()) e.name = 'A meal needs a name.';
  const s = Number(d.servings);
  if (!(Number.isInteger(s) && s >= 1 && s <= 1000)) e.servings = 'Whole number from 1 to 1000.';
  for (const k of ['prep', 'cook'] as const) {
    const v = minutes(d[k]);
    if (v !== undefined && !(Number.isInteger(v) && v >= 0 && v <= MAX_MINUTES)) e[k] = 'Minutes as a whole number.';
  }
  const steps = d.steps.filter((x) => x.text.trim());
  if (steps.length > MAX_STEPS) e.steps = `At most ${MAX_STEPS} steps.`;
  else if (steps.some((x) => x.text.trim().length > MAX_STEP_TEXT)) e.steps = `A step can have at most ${MAX_STEP_TEXT} characters.`;
  for (const i of d.ingredients) {
    const blank = !i.name.trim() && !i.amount.trim() && !i.unit.trim() && !i.note.trim();
    if (blank) continue; // empty rows are dropped
    if (!i.name.trim() || (i.amount.trim() !== '' && parseAmount(i.amount) === undefined)) e.ingredients.add(i.key);
  }
  return e;
}

export function hasErrors(e: DraftErrors): boolean {
  return !!(e.name || e.servings || e.prep || e.cook || e.steps || e.ingredients.size);
}

/** The draft's meal fields as stored data. Call only when [validateDraft] found nothing. */
export function mealData(d: MealDraft): MealData {
  return {
    name: d.name.trim(),
    default_servings: Number(d.servings),
    notes: clean(d.notes),
    url: clean(d.url),
    steps: d.steps
      .filter((s) => s.text.trim())
      .map((s) => ({ text: s.text.trim(), section: clean(s.section)?.slice(0, MAX_SECTION) })),
    prep_minutes: minutes(d.prep),
    cook_minutes: minutes(d.cook),
    image_url: clean(d.imageUrl),
    tags: labels(d.tags).slice(0, MAX_LABELS),
    course: labels(d.course).slice(0, MAX_LABELS),
    cuisine: clean(d.cuisine)?.slice(0, MAX_LABEL),
    diets: [...new Set(d.diets)],
    difficulty: d.difficulty,
  };
}

const same = (a: unknown, b: unknown) => JSON.stringify(a ?? null) === JSON.stringify(b ?? null);
const stepsKey = (s: RecipeStep[] | undefined) => (s ?? []).map((x) => ({ text: x.text, section: x.section ?? null }));

/**
 * The meal fields the user changed: [draft] compared with [base], the form as it was opened.
 * Comparing with the form's starting point (not the meal's current state) means fields someone
 * else changed meanwhile are left alone unless they were edited here too.
 */
export function mealChanges(base: MealDraft, draft: MealDraft): MealField[] {
  const a = mealData(base);
  const b = mealData(draft);
  const out: MealField[] = [];
  if (a.name !== b.name) out.push({ type: 'name', value: b.name });
  if (a.default_servings !== b.default_servings) out.push({ type: 'default_servings', value: b.default_servings });
  if (a.notes !== b.notes) out.push({ type: 'notes', value: b.notes });
  if (a.url !== b.url) out.push({ type: 'url', value: b.url });
  if (!same(stepsKey(a.steps), stepsKey(b.steps))) out.push({ type: 'steps', value: b.steps ?? [] });
  if (a.prep_minutes !== b.prep_minutes) out.push({ type: 'prep_minutes', value: b.prep_minutes });
  if (a.cook_minutes !== b.cook_minutes) out.push({ type: 'cook_minutes', value: b.cook_minutes });
  if (a.image_url !== b.image_url) out.push({ type: 'image_url', value: b.image_url });
  if (!same(a.tags, b.tags)) out.push({ type: 'tags', value: b.tags ?? [] });
  if (!same(a.course, b.course)) out.push({ type: 'course', value: b.course ?? [] });
  if (a.cuisine !== b.cuisine) out.push({ type: 'cuisine', value: b.cuisine });
  if (!same([...(a.diets ?? [])].sort(), [...(b.diets ?? [])].sort())) out.push({ type: 'diets', value: b.diets ?? [] });
  if (a.difficulty !== b.difficulty) out.push({ type: 'difficulty', value: b.difficulty });
  return out;
}

export interface IngredientValues {
  name: string;
  amount: number | undefined;
  unit: string | undefined;
  note: string | undefined;
  section: string | undefined;
}

export interface IngredientChanges {
  added: IngredientValues[];
  /** Only the changed values are set; `name` set means a different item. */
  changed: Array<{ id: string } & Partial<IngredientValues>>;
  removed: string[];
}

function ingredientValues(i: IngredientDraft): IngredientValues {
  return { name: i.name.trim(), amount: parseAmount(i.amount), unit: clean(i.unit), note: clean(i.note), section: clean(i.section)?.slice(0, MAX_SECTION) };
}

const isBlank = (i: IngredientDraft) => !i.name.trim() && !i.amount.trim() && !i.unit.trim() && !i.note.trim();

/** Ingredient creates, per-field updates and deletes turning [base] into [draft]. */
export function ingredientChanges(base: MealDraft, draft: MealDraft): IngredientChanges {
  const before = new Map(base.ingredients.filter((i) => i.id).map((i) => [i.id!, ingredientValues(i)]));
  const out: IngredientChanges = { added: [], changed: [], removed: [] };
  const kept = new Set<string>();
  for (const i of draft.ingredients) {
    if (isBlank(i)) continue;
    const v = ingredientValues(i);
    const old = i.id ? before.get(i.id) : undefined;
    if (!i.id || !old) {
      out.added.push(v);
      continue;
    }
    kept.add(i.id);
    const c: { id: string } & Partial<IngredientValues> = { id: i.id };
    let any = false;
    for (const k of ['name', 'amount', 'unit', 'note', 'section'] as const) {
      const differs = k === 'name' ? v.name.toLowerCase().replace(/\s+/g, ' ') !== old.name.toLowerCase().replace(/\s+/g, ' ') : v[k] !== old[k];
      if (differs) {
        (c as Record<string, unknown>)[k] = v[k];
        any = true;
      }
    }
    if (any) out.changed.push(c);
  }
  for (const id of before.keys()) if (!kept.has(id)) out.removed.push(id);
  return out;
}

/** True when saving [draft] would change anything compared with [base]. */
export function draftDirty(base: MealDraft, draft: MealDraft): boolean {
  const c = ingredientChanges(base, draft);
  return mealChanges(base, draft).length > 0 || c.added.length + c.changed.length + c.removed.length > 0;
}

/** Moves the element at [from] to index [to]. */
export function move<T>(list: T[], from: number, to: number): T[] {
  if (from === to || from < 0 || from >= list.length || to < 0 || to >= list.length) return list;
  const out = [...list];
  out.splice(to, 0, ...out.splice(from, 1));
  return out;
}
