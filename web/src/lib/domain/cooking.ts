import { fold } from './mealFilter';

/*
 * Logic behind cooking mode: durations in step text, the ingredients a step mentions, and
 * splitting long steps for display. Shared with Android (domain/Cooking.kt) and pinned down by
 * docs/fixtures/cooking-*.json (read by cooking.test.ts); change both together.
 */

// ---------- timers ----------

/** A duration found in step text: [start, end) in the original text, its length and a timer name. */
export interface StepDuration {
  start: number;
  end: number;
  seconds: number;
  name: string;
}

const NUM = String.raw`(?:\d+(?:[.,]\d+)?\s?[½¼¾⅓⅔]?|[½¼¾⅓⅔])`;
const HOURS = String.raw`hours?|hrs?\.?|h|stunden?|std\.?`;
const MINUTES = String.raw`minutes?|minuten?|mins?\.?`;
const SECONDS = String.raw`seconds?|secs?\.?|sekunden?|sek\.?`;

/** One amount + unit; a range (`5-7`, `5 to 7`, `5 bis 7`) keeps both numbers. */
const PART = new RegExp(
  String.raw`(?<![\p{L}\p{N}.,])(${NUM})(?:\s*(?:-|–|—|to|bis|or|oder)\s*(${NUM}))?\s*-?\s*(${HOURS}|${MINUTES}|${SECONDS})(?![\p{L}\p{N}])`,
  'giu',
);

/** Words for "half an hour" / "an hour" without a number. */
const WORDS = /(?<!\p{L})(half an hour|an hour|a half hour|eine halbe stunde|einer halben stunde|eine stunde|einer stunde)(?!\p{L})/giu;

/** What may stand between two parts of one duration: `1 hour 15 minutes`, `1 Stunde und 15 Minuten`. */
const JOINER = /^\s*(?:,|and|und|&)?\s*$/iu;

const UNIT_WORD = new RegExp(`^(?:${HOURS}|${MINUTES}|${SECONDS})$`, 'iu');

const TOKEN = /[\p{L}][\p{L}'’-]*|[,;:]/gu;

/** Words left out of timer names: articles, prepositions and fillers (English and German). */
export const FILLER = new Set([
  'the', 'a', 'an', 'for', 'about', 'approx', 'approximately', 'another', 'further', 'more', 'of', 'to', 'at',
  'on', 'with', 'in', 'into', 'over', 'under', 'it', 'them', 'least', 'der', 'die', 'das', 'den', 'dem', 'des',
  'ein', 'eine', 'einen', 'einem', 'einer', 'für', 'ca', 'etwa', 'ungefähr', 'weitere', 'weiteren', 'noch', 'zu',
  'bei', 'auf', 'mit', 'im', 'ins', 'am', 'es', 'sie', 'lang', 'lange', 'mindestens', 'nochmals',
]);

/** Words that end a clause for timer names, like `,` `;` `:` do. */
export const CLAUSE_WORDS = new Set(['and', 'und', 'then', 'dann', 'or', 'oder', 'until', 'bis', 'while', 'während']);

interface Part {
  start: number;
  end: number;
  seconds: number;
  /** 2 = hours, 1 = minutes, 0 = seconds. */
  unitRank: number;
}

const FRACTIONS: Record<string, number> = { '½': 0.5, '¼': 0.25, '¾': 0.75, '⅓': 1 / 3, '⅔': 2 / 3 };

function number(text: string): number {
  const t = text.replace(/ /g, '');
  const fraction = FRACTIONS[t.slice(-1)];
  const whole = (fraction != null ? t.slice(0, -1) : t).replace(',', '.');
  const n = whole === '' ? 0 : Number(whole);
  return (Number.isFinite(n) ? n : 0) + (fraction ?? 0);
}

function unitRank(unit: string): number {
  const u = unit.toLowerCase().replace(/\.+$/, '');
  if (u.startsWith('h') || u.startsWith('st')) return 2;
  if (u.startsWith('m')) return 1;
  return 0;
}

function parts(text: string): Part[] {
  const found: Part[] = [];
  for (const m of text.matchAll(PART)) {
    const upper = m[2] || m[1];
    const rank = unitRank(m[3]);
    const factor = rank === 2 ? 3600 : rank === 1 ? 60 : 1;
    found.push({ start: m.index!, end: m.index! + m[0].length, seconds: number(upper) * factor, unitRank: rank });
  }
  for (const m of text.matchAll(WORDS)) {
    const v = m[0].toLowerCase();
    const half = v.includes('half') || v.includes('halb');
    found.push({ start: m.index!, end: m.index! + m[0].length, seconds: half ? 1800 : 3600, unitRank: 2 });
  }
  return found.sort((a, b) => a.start - b.start);
}

/**
 * Durations in [text], in order. Ranges use the upper bound (`5-7 Minuten` → 7 min), parts
 * with falling units are joined (`1 hour 15 minutes` → 75 min). Zero-length durations are dropped.
 */
export function detectDurations(text: string): StepDuration[] {
  const merged: Part[] = [];
  for (const p of parts(text)) {
    const last = merged[merged.length - 1];
    if (last && p.start < last.end) continue;
    if (last && p.unitRank < last.unitRank && JOINER.test(text.slice(last.end, p.start))) {
      merged[merged.length - 1] = { start: last.start, end: p.end, seconds: last.seconds + p.seconds, unitRank: p.unitRank };
    } else {
      merged.push(p);
    }
  }
  return merged
    .map((p) => ({ p, s: Math.round(p.seconds) }))
    .filter(({ s }) => s > 0)
    .map(({ p, s }) => ({ start: p.start, end: p.end, seconds: s, name: timerName(text, p.start, p.end) }));
}

/**
 * A short name for a timer from the clause the duration is in: the words before it, back to
 * `,` `;` `:`, a clause word or the sentence start; without fillers, one-letter words and unit
 * words (`Simmer the sauce for 10 minutes` → `Simmer sauce`). With fewer than two words, the
 * words after the duration up to the next such stop are added (`Den Reis 10 Minuten kochen` →
 * `Reis kochen`). At most three words, the first upper-cased; empty when there are none.
 */
export function timerName(text: string, start: number, end: number): string {
  const b = sentenceStarts(text);
  const sentenceStart = b.filter((i) => i <= start).pop() ?? 0;
  const sentenceEnd = b.find((i) => i > start) ?? text.length;
  const clause = (tokens: string[]) => {
    const stop = tokens.findIndex((t) => t === ',' || t === ';' || t === ':' || CLAUSE_WORDS.has(t.toLowerCase()));
    return (stop < 0 ? tokens : tokens.slice(0, stop)).filter(
      (w) => w.length > 1 && !FILLER.has(w.toLowerCase()) && !UNIT_WORD.test(w),
    );
  };
  const tokens = (s: string) => Array.from(s.matchAll(TOKEN), (m) => m[0]);
  const before = clause(tokens(text.slice(sentenceStart, start)).reverse()).reverse();
  const after = clause(tokens(text.slice(end, Math.max(end, sentenceEnd))));
  const picked = (before.length >= 2 ? before : [...before, ...after]).slice(0, 3).join(' ');
  return picked.charAt(0).toUpperCase() + picked.slice(1);
}

// ---------- splitting ----------

/** Steps longer than this (or with 3+ sentences and longer than [SPLIT_SHORT]) are split for display. */
export const SPLIT_LONG = 300;
export const SPLIT_SHORT = 160;

/** Words that end with a period without ending a sentence (compared folded, without dots). */
const ABBREVIATIONS = new Set([
  'ca', 'zb', 'bzw', 'evtl', 'ggf', 'usw', 'etc', 'eg', 'ie', 'vs', 'approx', 'min', 'mins', 'sek', 'sec', 'std',
  'hr', 'hrs', 'tbsp', 'tsp', 'el', 'tl', 'msp', 'pkg', 'pck', 'gr', 'nr', 'no', 'dr', 'st', 'mr', 'mrs', 'ms',
  'max', 'mind', 'geh', 'gestr', 'u', 'o', 'inkl', 'incl', 'oz', 'lb', 'lbs', 'fl', 'pt', 'qt', 'deg',
]);

const END = /[.!?…]+["'”’)\]]*(?=\s+["'“‘([]?[\p{Lu}\p{N}])/gu;

/**
 * Indices where sentences start (always including 0). A sentence ends at `.`, `!`, `?` or `…`
 * followed by space and an uppercase letter or digit, unless the word before is an
 * abbreviation (`ca.`, `z.B.`, `e.g.`, `Min.`), a single letter, or a bare number (`3. Tag`).
 */
export function sentenceStarts(text: string): number[] {
  const out = [0];
  for (const m of text.matchAll(END)) {
    if (m[0].startsWith('.') && !endsSentence(text, m.index!)) continue;
    let i = m.index! + m[0].length;
    while (i < text.length && /\s/.test(text[i])) i++;
    out.push(i);
  }
  return out;
}

function endsSentence(text: string, dot: number): boolean {
  let s = dot;
  while (s > 0 && !/\s/.test(text[s - 1]) && text[s - 1] !== '(') s--;
  const word = text.slice(s, dot);
  if (word === '') return true;
  if (word.includes('.')) return false; // z.B, e.g, u.a
  if (/^\d+$/.test(word)) return false; // ordinals: "am 3. Tag"
  const folded = fold(word).replace(/\P{L}/gu, '');
  if (folded.length === 1) return false;
  return !ABBREVIATIONS.has(folded);
}

export function sentences(text: string): string[] {
  const b = [...sentenceStarts(text), text.length];
  const out: string[] = [];
  for (let i = 0; i + 1 < b.length; i++) {
    const s = text.slice(b[i], b[i + 1]).trim();
    if (s) out.push(s);
  }
  return out;
}

/**
 * A step as shown in cooking mode: unchanged when it is short, otherwise sentences packed into
 * sub-steps of at most two sentences and about [SPLIT_LONG] characters each (a longer sentence
 * stays whole).
 */
export function splitStep(text: string): string[] {
  const t = text.trim();
  const all = sentences(t);
  if (all.length < 2) return [t];
  if (t.length <= SPLIT_LONG && !(all.length >= 3 && t.length > SPLIT_SHORT)) return [t];
  const out: string[] = [];
  let current: string[] = [];
  for (const s of all) {
    const len = current.reduce((n, c) => n + c.length + 1, 0) + s.length;
    if (current.length > 0 && (current.length >= 2 || len > SPLIT_LONG)) {
      out.push(current.join(' '));
      current = [];
    }
    current.push(s);
  }
  if (current.length > 0) out.push(current.join(' '));
  return out;
}

// ---------- ingredients ----------

/** An ingredient a step can mention. */
export interface StepIngredientCandidate {
  id: string;
  name: string;
  section?: string | null;
}

/** Lowercase ASCII-ish words: diacritics dropped, ß → ss, punctuation as spaces. */
export function words(text: string): string[] {
  return text
    .toLowerCase()
    .replace(/ß/g, 'ss')
    .normalize('NFD')
    .replace(/\p{M}+/gu, '')
    .split(/[^\p{L}\p{N}]+/u)
    .filter(Boolean);
}

/** The part of an item name that is matched: without `(…)` and anything after a comma. */
export function core(name: string): string {
  return name.replace(/\([^)]*\)/g, ' ').split(',')[0];
}

/**
 * A word and its singular guesses: English `-s`, `-es`, `-ies` → `-y`; German `-n`, `-en`,
 * `-e`, `-er`, `-s`. Stems stay at least three letters long (`-er` two: Ei/Eier).
 */
export function forms(word: string): Set<string> {
  const out = new Set([word]);
  const strip = (suffix: string, replacement = '', minStem = 3) => {
    if (word.endsWith(suffix) && word.length - suffix.length >= minStem) out.add(word.slice(0, -suffix.length) + replacement);
  };
  strip('ies', 'y');
  strip('es');
  strip('s');
  strip('en');
  strip('n');
  strip('e');
  strip('er', '', 2);
  return out;
}

function same(a: string, b: string): boolean {
  if (a === b) return true;
  const fb = forms(b);
  for (const f of forms(a)) if (fb.has(f)) return true;
  return false;
}

/**
 * The ingredients [text] mentions (ids), in order of first mention. Names match whole words,
 * ignoring case, accents and simple plurals; longer names win (`olive oil` takes those words
 * before `oil` is looked for). When several ingredients have the same name and some are in
 * the step's [section], only those count.
 */
export function matchStepIngredients(
  text: string,
  ingredients: StepIngredientCandidate[],
  section?: string | null,
): string[] {
  const ws = words(text);
  const used = new Array<boolean>(ws.length).fill(false);
  const byName = new Map<string, { c: StepIngredientCandidate; name: string[] }[]>();
  for (const c of ingredients) {
    const name = words(core(c.name));
    if (name.length === 0) continue;
    const key = name.join(' ');
    const g = byName.get(key);
    if (g) g.push({ c, name });
    else byName.set(key, [{ c, name }]);
  }
  const order = [...byName.entries()].sort(
    (a, b) => b[1][0].name.length - a[1][0].name.length || b[0].length - a[0].length,
  );
  const wanted = section?.trim() ? fold(section) : undefined;
  const firstAt: Array<{ at: number; c: StepIngredientCandidate }> = [];
  for (const [, group] of order) {
    const name = group[0].name;
    let first = -1;
    let i = 0;
    while (i + name.length <= ws.length) {
      if (name.every((n, k) => !used[i + k] && same(ws[i + k], n))) {
        if (first < 0) first = i;
        for (let k = 0; k < name.length; k++) used[i + k] = true;
        i += name.length;
      } else i++;
    }
    if (first < 0) continue;
    const inSection = group.filter(({ c }) => wanted != null && c.section != null && fold(c.section) === wanted);
    for (const { c } of inSection.length ? inSection : group) firstAt.push({ at: first, c });
  }
  const pos = new Map(ingredients.map((c, i) => [c.id, i]));
  const ids = firstAt.sort((a, b) => a.at - b.at || pos.get(a.c.id)! - pos.get(b.c.id)!).map((x) => x.c.id);
  return [...new Set(ids)];
}

// ---------- cooking mode screens ----------

/** One screen in cooking mode: a stored step, or a part of a long one. */
export interface CookStep {
  text: string;
  section?: string;
  /** 0-based index of the stored step. */
  step: number;
  /** 0-based part of the stored step, and how many parts it was split into. */
  part: number;
  parts: number;
}

export function cookSteps(steps: Array<{ text: string; section?: string }>): CookStep[] {
  const out: CookStep[] = [];
  steps.forEach((s, step) => {
    if (!s.text.trim()) return;
    const parts = splitStep(s.text);
    const section = s.section?.trim() || undefined;
    parts.forEach((text, part) => out.push({ text, section, step, part, parts: parts.length }));
  });
  return out;
}

/** Step text cut into plain runs and durations (shown as timer chips). */
export type TextRun = { text: string; duration?: StepDuration };

export function textRuns(text: string): TextRun[] {
  const out: TextRun[] = [];
  let at = 0;
  for (const d of detectDurations(text)) {
    if (d.start > at) out.push({ text: text.slice(at, d.start) });
    out.push({ text: text.slice(d.start, d.end), duration: d });
    at = d.end;
  }
  if (at < text.length) out.push({ text: text.slice(at) });
  return out;
}
