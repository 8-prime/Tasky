import { describe, expect, it } from 'vitest';
import { Hlc, type HlcState } from './hlc';

describe('Hlc', () => {
  let now = 0x0193a4f1c2d0;
  const clock = (state: HlcState = { ms: 0, counter: 0, offsetMs: 0 }) => new Hlc('7f3a9c01e5b24d88', state, () => now);

  it('formats', () => {
    expect(Hlc.format(0x0193a4f1c2d0, 0, '7f3a9c01e5b24d88')).toBe('0193a4f1c2d0-0000-7f3a9c01e5b24d88');
    expect(Hlc.format(255, 3, 'n')).toBe('0000000000ff-0003-n');
    expect(Hlc.format(255, 3, 'n') < Hlc.format(256, 0, 'n')).toBe(true);
  });

  it('uses the wall clock and counts within the same millisecond', () => {
    now = 0x0193a4f1c2d0;
    const hlc = clock();
    expect(hlc.next()).toBe('0193a4f1c2d0-0000-7f3a9c01e5b24d88');
    expect(hlc.next()).toBe('0193a4f1c2d0-0001-7f3a9c01e5b24d88');
    now += 1;
    expect(hlc.next()).toBe('0193a4f1c2d1-0000-7f3a9c01e5b24d88');
  });

  it('never goes backwards when the clock does', () => {
    now = 0x0193a4f1c2d0;
    const hlc = clock();
    const a = hlc.next();
    now -= 10_000;
    const b = hlc.next();
    const c = hlc.next();
    expect(a < b && b < c).toBe(true);
    expect(b).toBe('0193a4f1c2d0-0001-7f3a9c01e5b24d88');
  });

  it('applies the server offset', () => {
    now = 0x0193a4f1c2d0;
    const hlc = clock();
    hlc.observeServerTime(now + 60_000); // the server is a minute ahead
    expect(hlc.offsetMs).toBe(60_000);
    expect(hlc.next()).toBe(Hlc.format(now + 60_000, 0, '7f3a9c01e5b24d88'));
  });

  it('recovers from a clock that was far ahead', () => {
    now = 0x0193a4f1c2d0;
    // A previous HLC 10 minutes ahead would only produce ops the server rejects (clock_skew).
    expect(clock({ ms: now + 10 * 60_000, counter: 5, offsetMs: 0 }).next()).toBe(Hlc.format(now, 0, '7f3a9c01e5b24d88'));
    // But one 1 minute ahead is kept, so edits stay ordered.
    expect(clock({ ms: now + 60_000, counter: 5, offsetMs: 0 }).next()).toBe(Hlc.format(now + 60_000, 6, '7f3a9c01e5b24d88'));
  });

  it('moves to the next millisecond when the counter overflows', () => {
    now = 0x0193a4f1c2d0;
    expect(clock({ ms: now, counter: 0xffff, offsetMs: 0 }).next()).toBe(Hlc.format(now + 1, 0, '7f3a9c01e5b24d88'));
  });

  it('reports its state', () => {
    now = 0x0193a4f1c2d0;
    let saved: HlcState | undefined;
    const hlc = new Hlc('n1', undefined, () => now, (s) => (saved = s));
    hlc.next();
    hlc.next();
    expect(saved).toEqual({ ms: now, counter: 1, offsetMs: 0 });
  });

  it('makes valid random node ids', () => {
    for (let i = 0; i < 20; i++) expect(Hlc.randomNodeId()).toMatch(/^[a-z0-9]{16}$/);
  });

  it('rejects an invalid node', () => {
    expect(() => new Hlc('Not-Valid')).toThrow();
  });
});
