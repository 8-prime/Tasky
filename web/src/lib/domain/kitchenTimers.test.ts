import { describe, expect, it } from 'vitest';
import {
  extendTimer,
  formatClock,
  formatDuration,
  isDue,
  pauseTimer,
  remainingMs,
  resumeTimer,
  startTimer,
} from './kitchenTimers';

describe('kitchen timers', () => {
  const t0 = 1_000_000;
  const t = startTimer('t1', 'Simmer sauce', 'm1', 600, t0);

  it('counts down from its end time', () => {
    expect(remainingMs(t, t0 + 90_000)).toBe(510_000);
    expect(remainingMs(t, t0 + 700_000)).toBe(0);
    expect(isDue(t, t0 + 599_999)).toBe(false);
    expect(isDue(t, t0 + 600_000)).toBe(true);
  });

  it('pauses and resumes', () => {
    const p = pauseTimer(t, t0 + 100_000);
    expect(p.endsAt).toBeNull();
    expect(remainingMs(p, t0 + 900_000)).toBe(500_000);
    expect(isDue(p, t0 + 900_000)).toBe(false);
    const r = resumeTimer(p, t0 + 900_000);
    expect(remainingMs(r, t0 + 1_000_000)).toBe(400_000);
  });

  it('adds a minute, also when paused or finished', () => {
    expect(remainingMs(extendTimer(t, t0), t0)).toBe(660_000);
    expect(remainingMs(extendTimer(pauseTimer(t, t0), t0), t0)).toBe(660_000);
    const done = { ...t, finished: true };
    const again = extendTimer(done, t0 + 700_000);
    expect(again.finished).toBe(false);
    expect(remainingMs(again, t0 + 700_000)).toBe(60_000);
  });

  it('formats', () => {
    expect(formatClock(0)).toBe('0:00');
    expect(formatClock(245_000)).toBe('4:05');
    expect(formatClock(244_100)).toBe('4:05');
    expect(formatClock(3_729_000)).toBe('1:02:09');
    expect(formatDuration(4500)).toBe('1 h 15 min');
    expect(formatDuration(30)).toBe('30 s');
  });
});
