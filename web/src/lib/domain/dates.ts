/** Calendar dates as `YYYY-MM-DD` strings, computed in UTC so time zones and DST don't matter. */

function toDate(day: string): Date {
  const [y, m, d] = day.split('-').map(Number);
  return new Date(Date.UTC(y, m - 1, d));
}

function fromDate(date: Date): string {
  return date.toISOString().slice(0, 10);
}

/** Today in the browser's time zone. */
export function today(now: Date = new Date()): string {
  const y = now.getFullYear();
  const m = String(now.getMonth() + 1).padStart(2, '0');
  const d = String(now.getDate()).padStart(2, '0');
  return `${y}-${m}-${d}`;
}

export function addDays(day: string, n: number): string {
  const d = toDate(day);
  d.setUTCDate(d.getUTCDate() + n);
  return fromDate(d);
}

/** 0 = Monday … 6 = Sunday. */
export function weekday(day: string): number {
  return (toDate(day).getUTCDay() + 6) % 7;
}

/** The Monday of the week [day] is in. Weeks start on Monday. */
export function weekStart(day: string): string {
  return addDays(day, -weekday(day));
}

export function weekDays(monday: string): string[] {
  return Array.from({ length: 7 }, (_, i) => addDays(monday, i));
}

export function isValidDate(day: string): boolean {
  return /^\d{4}-\d{2}-\d{2}$/.test(day) && fromDate(toDate(day)) === day;
}

/** "Mon 3 Nov" style label in the browser's language. */
export function formatDay(day: string, opts: Intl.DateTimeFormatOptions = { weekday: 'short', day: 'numeric', month: 'short' }): string {
  return new Intl.DateTimeFormat(undefined, { ...opts, timeZone: 'UTC' }).format(toDate(day));
}

/** "November 2026". */
export function formatMonth(month: string): string {
  return new Intl.DateTimeFormat(undefined, { month: 'long', year: 'numeric', timeZone: 'UTC' }).format(toDate(`${month}-01`));
}
