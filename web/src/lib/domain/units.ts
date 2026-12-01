/** Recommended unit codes, offered in the unit picker (docs/API.md). */
export const UNIT_CODES = ['g', 'kg', 'ml', 'l', 'tsp', 'tbsp', 'pcs'];

/** A group of units that can be added up: `mass`, `volume`, `count`, or any other unit text. */
export type Dimension = { kind: 'mass' } | { kind: 'volume' } | { kind: 'count' } | { kind: 'other'; unit: string };

/** A summed amount in a dimension. [base] is in g, ml or pcs; for other units in the unit itself. */
export interface Quantity {
  dimension: Dimension;
  base: number;
  units: Set<string>;
}

const FACTORS: Record<string, [Dimension['kind'], number]> = {
  g: ['mass', 1],
  kg: ['mass', 1000],
  ml: ['volume', 1],
  l: ['volume', 1000],
  tsp: ['volume', 5],
  tbsp: ['volume', 15],
  pcs: ['count', 1],
};

/** Codes are matched ignoring case and surrounding spaces; a missing unit counts as `pcs`. */
function lookup(unit: string | undefined): [Dimension, number] {
  const u = unit?.trim() ?? '';
  if (u === '') return [{ kind: 'count' }, 1];
  const f = FACTORS[u.toLowerCase()];
  if (f) return [{ kind: f[0] } as Dimension, f[1]];
  return [{ kind: 'other', unit: u }, 1];
}

function dimKey(d: Dimension): string {
  return d.kind === 'other' ? `other:${d.unit}` : d.kind;
}

export function dimensionOf(unit: string | undefined): Dimension {
  return lookup(unit)[0];
}

/**
 * Sums amounts per dimension. Entries without an amount are ignored here (they still count
 * toward the line). Order: mass, volume, count, then other units by first appearance.
 */
export function sum(amounts: Array<[number | undefined, string | undefined]>): Quantity[] {
  const totals = new Map<string, Quantity>();
  for (const [amount, unit] of amounts) {
    if (amount == null) continue;
    const [dim, factor] = lookup(unit);
    const trimmed = unit?.trim();
    const code = trimmed ? (dim.kind === 'other' ? trimmed : trimmed.toLowerCase()) : 'pcs';
    const key = dimKey(dim);
    const q = totals.get(key) ?? { dimension: dim, base: 0, units: new Set<string>() };
    q.units.add(code);
    q.base += amount * factor;
    totals.set(key, q);
  }
  const order = ['mass', 'volume', 'count'];
  const rank = (q: Quantity) => {
    const i = order.indexOf(q.dimension.kind);
    return i < 0 ? order.length : i;
  };
  return [...totals.values()].sort((a, b) => rank(a) - rank(b));
}

/** At most two decimals, no trailing zeros: `1.25`, `0.5`, `3`. */
export function number(value: number): string {
  const rounded = Math.round(value * 100) / 100;
  return String(Object.is(rounded, -0) ? 0 : rounded);
}

function onlyUnits(units: Set<string>, unit: string): boolean {
  return units.size === 1 && units.has(unit);
}

/** `1.2 kg`, `750 g`, `3 tbsp`, `2 pcs`, `1 can`. */
export function formatQuantity(q: Quantity): string {
  switch (q.dimension.kind) {
    case 'mass':
      return q.base >= 1000 ? `${number(q.base / 1000)} kg` : `${number(q.base)} g`;
    case 'volume':
      // Spoons stay spoons when nothing else was added.
      if (onlyUnits(q.units, 'tsp')) return `${number(q.base / 5)} tsp`;
      if (onlyUnits(q.units, 'tbsp')) return `${number(q.base / 15)} tbsp`;
      return q.base >= 1000 ? `${number(q.base / 1000)} l` : `${number(q.base)} ml`;
    case 'count':
      return `${number(q.base)} pcs`;
    case 'other':
      return `${number(q.base)} ${q.dimension.unit}`;
  }
}

export function format(quantities: Quantity[]): string {
  return quantities.map(formatQuantity).join(' + ');
}

/** Parses user input like `1,5` or `2`. Undefined if blank or invalid. */
export function parseAmount(text: string): number | undefined {
  const t = text.trim().replace(',', '.');
  if (t === '' || !/^(\d+\.?\d*|\.\d+)$/.test(t)) return undefined;
  const v = Number(t);
  return Number.isFinite(v) && v >= 0 && v <= 1e9 ? v : undefined;
}

/** A single amount + unit for display, e.g. `200 g`. */
export function formatAmount(amount: number | undefined, unit: string | undefined): string {
  if (amount == null) return unit ?? '';
  if (!unit || unit.trim() === '') return number(amount);
  return `${number(amount)} ${unit.trim()}`;
}
