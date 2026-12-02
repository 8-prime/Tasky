/*
 * Kitchen timers as plain values. A running timer stores when it ends, not how much is left,
 * so it stays right however rarely the page gets to run (background tabs throttle intervals).
 */

export interface KitchenTimer {
  id: string;
  name: string;
  /** The meal it was started from, to link back to its cooking mode. */
  mealId: string;
  /** Length as started, plus any minutes added. */
  totalMs: number;
  /** Epoch ms when it rings; null while paused. */
  endsAt: number | null;
  /** Time left while paused. */
  leftMs: number;
  /** Set once it has rung. */
  finished: boolean;
}

export function startTimer(id: string, name: string, mealId: string, seconds: number, now: number): KitchenTimer {
  const ms = seconds * 1000;
  return { id, name, mealId, totalMs: ms, endsAt: now + ms, leftMs: ms, finished: false };
}

export function remainingMs(t: KitchenTimer, now: number): number {
  return t.finished ? 0 : t.endsAt != null ? Math.max(0, t.endsAt - now) : t.leftMs;
}

export function isDue(t: KitchenTimer, now: number): boolean {
  return !t.finished && t.endsAt != null && t.endsAt <= now;
}

export function pauseTimer(t: KitchenTimer, now: number): KitchenTimer {
  if (t.finished || t.endsAt == null) return t;
  return { ...t, endsAt: null, leftMs: Math.max(0, t.endsAt - now) };
}

export function resumeTimer(t: KitchenTimer, now: number): KitchenTimer {
  if (t.finished || t.endsAt != null) return t;
  return { ...t, endsAt: now + t.leftMs };
}

/** +1 min (or [ms]); a finished timer starts again with that much left. */
export function extendTimer(t: KitchenTimer, now: number, ms = 60_000): KitchenTimer {
  if (t.finished) return { ...t, finished: false, totalMs: t.totalMs + ms, endsAt: now + ms, leftMs: ms };
  if (t.endsAt == null) return { ...t, totalMs: t.totalMs + ms, leftMs: t.leftMs + ms };
  return { ...t, totalMs: t.totalMs + ms, endsAt: t.endsAt + ms };
}

/** `4:05`, `1:02:09`; rounds up so a timer shows 0:00 only when it is done. */
export function formatClock(ms: number): string {
  const s = Math.ceil(Math.max(0, ms) / 1000);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const ss = String(s % 60).padStart(2, '0');
  return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${ss}` : `${m}:${ss}`;
}

/** `10 min`, `1 h 15 min`, `30 s` for chips and default timer names. */
export function formatDuration(seconds: number): string {
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  const s = seconds % 60;
  return [h && `${h} h`, m && `${m} min`, s && `${s} s`].filter(Boolean).join(' ') || '0 s';
}
