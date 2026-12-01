import type { LiveEvent } from '../api/tasky-api';
import { parseJson, API_VERSION } from '../api/http';

const MIN_BACKOFF_MS = 1_000;
const MAX_BACKOFF_MS = 60_000;

/**
 * WebSocket subprotocols that carry what the Android app sends as headers, since browsers
 * can't set headers on a WebSocket: `tasky` (what the server answers with), the API version
 * and the bearer token. The server maps them to `x-tasky-api-version` and `Authorization`.
 */
export function liveProtocols(token: string): string[] {
  return ['tasky', `tasky.v${API_VERSION}`, `tasky.bearer.${token}`];
}

export function liveUrl(householdId: string, origin: Location = location): string {
  const scheme = origin.protocol === 'https:' ? 'wss:' : 'ws:';
  return `${scheme}//${origin.host}/api/v1/households/${householdId}/live`;
}

export interface LiveOptions {
  url: () => string | undefined;
  token: () => string | undefined;
  onEvent: (e: LiveEvent) => void;
  onConnected: (connected: boolean) => void;
  /** No `hello` arrives several times in a row: the session may have ended, so check it. */
  onRepeatedFailure?: () => void;
  /** No connection attempts while this says no (e.g. versions don't fit). */
  allowed?: () => boolean;
  socket?: (url: string, protocols: string[]) => WebSocket;
}

/**
 * Keeps `GET /households/{hid}/live` open while started, reconnecting with exponential
 * backoff. Events only signal changes; [LiveOptions.onEvent] decides what to do.
 */
export class LiveConnection {
  private ws: WebSocket | undefined;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private backoff = MIN_BACKOFF_MS;
  private failures = 0;
  private started = false;

  constructor(private readonly opts: LiveOptions) {}

  start(): void {
    if (this.started) return;
    this.started = true;
    this.connect();
  }

  stop(): void {
    this.started = false;
    clearTimeout(this.timer);
    this.timer = undefined;
    const ws = this.ws;
    this.ws = undefined;
    ws?.close(1000);
    this.opts.onConnected(false);
  }

  /** Reconnect now (e.g. the browser came back online). */
  kick(): void {
    if (!this.started || this.ws) return;
    clearTimeout(this.timer);
    this.backoff = MIN_BACKOFF_MS;
    this.connect();
  }

  private connect(): void {
    this.timer = undefined;
    if (!this.started) return;
    const url = this.opts.url();
    const token = this.opts.token();
    if (!url || !token) return;
    if (this.opts.allowed && !this.opts.allowed()) {
      this.schedule(MAX_BACKOFF_MS);
      return;
    }
    let gotHello = false;
    const ws = (this.opts.socket ?? ((u, p) => new WebSocket(u, p)))(url, liveProtocols(token));
    this.ws = ws;
    ws.onmessage = (msg) => {
      if (typeof msg.data !== 'string') return;
      let event: LiveEvent;
      try {
        event = parseJson<LiveEvent>(msg.data);
      } catch {
        return;
      }
      if (!gotHello) {
        gotHello = true;
        this.backoff = MIN_BACKOFF_MS;
        this.failures = 0;
        this.opts.onConnected(true);
      }
      this.opts.onEvent(event);
    };
    ws.onclose = () => {
      if (this.ws !== ws) return;
      this.ws = undefined;
      this.opts.onConnected(false);
      if (!gotHello && ++this.failures >= 3) {
        this.failures = 0;
        this.opts.onRepeatedFailure?.();
      }
      const delay = this.backoff;
      this.backoff = Math.min(this.backoff * 2, MAX_BACKOFF_MS);
      this.schedule(delay);
    };
  }

  private schedule(ms: number): void {
    if (!this.started) return;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => this.connect(), ms);
  }
}
