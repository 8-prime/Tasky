import type { ListEntryRow } from './rows';
import type { CategoryGroup, ListLine } from './shoppingList';
import { format } from './units';

/**
 * Plain text of a list or note for copying: the title, a blank line, then the content.
 * Lists show open items as `- item` and checked ones as `- [x] item` after them.
 */
function compose(title: string, content: string): string {
  return content.trim() === '' ? title.trim() : `${title.trim()}\n\n${content}`;
}

/** A note: its body as-is. */
export function noteText(title: string, body: string | undefined): string {
  return compose(title, (body ?? '').trimEnd());
}

/** A checklist: unchecked entries, then checked ones, each keeping its order. */
export function checklistText(title: string, entries: ListEntryRow[]): string {
  const open = entries.filter((e) => !e.checked).map((e) => `- ${e.text}`);
  const checked = entries.filter((e) => e.checked).map((e) => `- [x] ${e.text}`);
  return compose(title, [...open, ...checked].join('\n'));
}

function openLine(line: ListLine): string {
  const amounts = format(line.open);
  return amounts === '' ? line.name : `${line.name} (${amounts})`;
}

/**
 * A grocery list: open lines under their category headers (named [otherCategory] for no
 * category), with their open amounts; then checked lines.
 */
export function groceryText(title: string, groups: CategoryGroup[], checked: ListLine[], otherCategory: string): string {
  const sections = groups.map((g) => [g.category?.name ?? otherCategory, ...g.lines.map((l) => `- ${openLine(l)}`)].join('\n'));
  if (checked.length > 0) sections.push(checked.map((l) => `- [x] ${l.name}`).join('\n'));
  return compose(title, sections.join('\n\n'));
}
