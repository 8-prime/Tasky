/** Clock state: the last HLC issued and the estimated server clock offset. */
export interface HlcState {
  ms: number;
  counter: number;
  offsetMs: number;
}

const NODE = /^[a-z0-9]{1,32}$/;
/** The server rejects ops further ahead than this, so nothing issued beyond it can matter. */
const MAX_AHEAD_MS = 5 * 60 * 1000;

/**
 * Hybrid logical clock (docs/API.md "HLC"). Format `<12 hex ms>-<4 hex counter>-<node>`, so
 * string order equals time order. Wall time is corrected by the server offset learned on
 * every sync, which keeps ops inside the server's 5-minute skew window.
 */
export class Hlc {
  private lastMs: number;
  private counter: number;
  /** ≈ server time − local time. */
  offsetMs: number;

  constructor(
    private readonly node: string,
    initial: HlcState = { ms: 0, counter: 0, offsetMs: 0 },
    private readonly wallClock: () => number = Date.now,
    private readonly persist: (s: HlcState) => void = () => {},
  ) {
    if (!NODE.test(node)) throw new Error(`invalid HLC node id: ${node}`);
    this.lastMs = initial.ms;
    this.counter = initial.counter;
    this.offsetMs = initial.offsetMs;
  }

  next(): string {
    const now = this.wallClock() + this.offsetMs;
    if (now > this.lastMs || this.lastMs - now > MAX_AHEAD_MS) {
      // A clock that was far ahead (e.g. before the first sync fixed the offset) would get
      // every op rejected as clock_skew, so fall back to the corrected time.
      this.lastMs = now;
      this.counter = 0;
    } else if (this.counter >= 0xffff) {
      this.lastMs += 1;
      this.counter = 0;
    } else {
      this.counter += 1;
    }
    this.persist(this.state());
    return Hlc.format(this.lastMs, this.counter, this.node);
  }

  /** Call with `server_time_ms` from each response, as soon as it arrives. */
  observeServerTime(serverTimeMs: number): void {
    this.offsetMs = serverTimeMs - this.wallClock();
    this.persist(this.state());
  }

  state(): HlcState {
    return { ms: this.lastMs, counter: this.counter, offsetMs: this.offsetMs };
  }

  static format(ms: number, counter: number, node: string): string {
    return `${Math.floor(ms).toString(16).padStart(12, '0')}-${counter.toString(16).padStart(4, '0')}-${node}`;
  }

  static randomNodeId(): string {
    const bytes = new Uint8Array(8);
    crypto.getRandomValues(bytes);
    return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
  }
}
