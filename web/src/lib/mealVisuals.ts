/** Placeholder tiles for meals without a picture: the initial on a color from the app palette. */
const TILES: Array<{ bg: string; fg: string }> = [
  { bg: '#26413c', fg: '#c8e087' }, // teal / lime
  { bg: '#8ab0ab', fg: '#17211f' }, // sage
  { bg: '#c8e087', fg: '#26413c' }, // lime / teal
  { bg: '#b9314f', fg: '#ffffff' }, // raspberry
  { bg: '#3d6a62', fg: '#ffffff' }, // lighter teal
  { bg: '#e4edeb', fg: '#26413c' }, // sage tint
];

/** A stable tile color for [name] (same name, same color). */
export function mealTile(name: string): { bg: string; fg: string } {
  let h = 0;
  for (const ch of name.trim().toLowerCase()) h = (h * 31 + ch.codePointAt(0)!) >>> 0;
  return TILES[h % TILES.length];
}

/** The first letter of the name, upper-cased ("?" for none). */
export function initial(name: string): string {
  const ch = [...name.trim()][0];
  return ch ? ch.toLocaleUpperCase() : '?';
}
