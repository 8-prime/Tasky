import { ErrorCode, type ErrorBody, type ServerInfo } from './tasky-api';

/**
 * API versions (docs/API.md, "Versions"). The server constants live in `server/crates/tasky-api`
 * (`API_VERSION`, `MIN_CLIENT_API_VERSION`); the Android app's are in `ApiVersions`.
 */
export const API_VERSION = 5;
/** Oldest server protocol this client can work with (5: expense lines, which balances depend on). */
export const MIN_SERVER_API_VERSION = 5;
export const API_VERSION_HEADER = 'x-tasky-api-version';
const SERVER_HEADER = 'x-tasky-server-api-version';
const MIN_CLIENT_HEADER = 'x-tasky-min-client-api-version';

export type Compatibility = 'unknown' | 'ok' | 'app_outdated' | 'server_outdated';

export function evaluate(serverApi: number, minClientApi: number | undefined): Compatibility {
  if ((minClientApi ?? 1) > API_VERSION) return 'app_outdated';
  if (serverApi < MIN_SERVER_API_VERSION) return 'server_outdated';
  return 'ok';
}

/** A non-2xx answer from the server, or no answer at all (`status` 0). */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: ErrorCode | undefined,
    message: string,
  ) {
    super(message);
    this.name = 'ApiError';
  }
}

/** Thrown instead of talking to a server this client can't work with. Local edits stay queued. */
export class IncompatibleError extends Error {
  constructor(readonly compatibility: Compatibility) {
    super(`Incompatible server: ${compatibility}`);
    this.name = 'IncompatibleError';
  }
}

/** JSON as the server sends it: `null` for missing optional fields, which become `undefined` here. */
export function parseJson<T>(text: string): T {
  return JSON.parse(text, (_k, v) => (v === null ? undefined : v)) as T;
}

/** The generated types use `undefined` for "no value"; the server wants `null` (e.g. to clear a field). */
export function toJson(value: unknown): string {
  return JSON.stringify(value, (_k, v) => (v === undefined ? null : v));
}

/** A request body sent as is instead of as JSON. */
class RawBody {
  constructor(
    readonly blob: Blob,
    readonly contentType: string,
  ) {}
}

export interface ApiHooks {
  /** The session token was refused (401 unauthorized): sign out. */
  onUnauthorized?: () => void;
  /** Called whenever the version verdict changes. */
  onCompatibility?: (c: Compatibility) => void;
}

/**
 * Talks to the same origin the page was served from: `/api/v1/...` with the version header on
 * every request and the bearer token once signed in.
 */
export class Api {
  token: string | undefined;
  private compat: Compatibility = 'unknown';
  private checking: Promise<void> | undefined;

  constructor(
    private readonly hooks: ApiHooks = {},
    private readonly base = '/api/v1',
    private readonly fetchImpl: typeof fetch = (...args) => fetch(...args),
  ) {}

  get compatibility(): Compatibility {
    return this.compat;
  }

  private record(c: Compatibility): void {
    if (c === this.compat) return;
    this.compat = c;
    this.hooks.onCompatibility?.(c);
  }

  /** Signing out: the next request checks versions again. */
  resetCompatibility(): void {
    this.record('unknown');
  }

  async serverInfo(): Promise<ServerInfo> {
    return this.raw<ServerInfo>('GET', '/server-info', undefined, false);
  }

  /** Checks `GET /server-info` before the first other request, unless the last answer was fine. */
  async ensureCompatible(): Promise<void> {
    if (this.compat !== 'ok') {
      this.checking ??= this.serverInfo()
        .then((info) => this.record(evaluate(info.api_version, info.min_client_api_version)))
        .finally(() => (this.checking = undefined));
      await this.checking;
    }
    if (this.compat !== 'ok') throw new IncompatibleError(this.compat);
  }

  async request<T>(method: string, path: string, body?: unknown, auth = true): Promise<T> {
    await this.ensureCompatible();
    return this.raw<T>(method, path, body, auth);
  }

  /** A binary download such as a recipe PDF. */
  async download(path: string): Promise<Blob> {
    await this.ensureCompatible();
    return (await this.send('GET', path, undefined, true)).blob();
  }

  /** Sends [body] as is (e.g. a receipt photo) and reads a JSON answer. [signal] cancels it. */
  async upload<T>(path: string, body: Blob, contentType: string, signal?: AbortSignal): Promise<T> {
    await this.ensureCompatible();
    const text = await (await this.send('POST', path, new RawBody(body, contentType), true, signal)).text();
    return (text ? parseJson<T>(text) : undefined) as T;
  }

  private async raw<T>(method: string, path: string, body: unknown, auth: boolean): Promise<T> {
    const text = await (await this.send(method, path, body, auth)).text();
    return (text ? parseJson<T>(text) : undefined) as T;
  }

  /**
   * Sends the request: [body] as JSON, or a `RawBody` as is. A non-2xx answer throws an
   * `ApiError`; a cancelled one rethrows the `AbortError`.
   */
  private async send(method: string, path: string, body: unknown, auth: boolean, signal?: AbortSignal): Promise<Response> {
    const headers: Record<string, string> = { [API_VERSION_HEADER]: String(API_VERSION) };
    const raw = body instanceof RawBody ? body : undefined;
    if (raw) headers['content-type'] = raw.contentType;
    else if (body !== undefined) headers['content-type'] = 'application/json';
    if (auth && this.token) headers.authorization = `Bearer ${this.token}`;
    let response: Response;
    try {
      response = await this.fetchImpl(this.base + path, {
        method,
        headers,
        body: raw ? raw.blob : body === undefined ? undefined : toJson(body),
        signal,
      });
    } catch (e) {
      if (signal?.aborted) throw e;
      throw new ApiError(0, undefined, `Can’t reach the server (${e instanceof Error ? e.message : String(e)}).`);
    }
    this.observeHeaders(response.headers);
    if (!response.ok) {
      const text = await response.text();
      let err: ErrorBody | undefined;
      try {
        err = parseJson<ErrorBody>(text);
      } catch {
        // A proxy's error page, for example.
      }
      const code = err?.error;
      if (response.status === 426 || code === ErrorCode.ClientOutdated) this.record('app_outdated');
      if (response.status === 401 && code === ErrorCode.Unauthorized && auth) this.hooks.onUnauthorized?.();
      throw new ApiError(response.status, code, err?.message ?? `${response.status} ${response.statusText}`.trim());
    }
    return response;
  }

  /** Responses without the headers (e.g. a proxy's error page) don't change the verdict. */
  private observeHeaders(headers: Headers): void {
    const server = headers.get(SERVER_HEADER);
    if (server == null) return;
    const min = headers.get(MIN_CLIENT_HEADER);
    const serverApi = Number(server);
    if (!Number.isFinite(serverApi)) return;
    this.record(evaluate(serverApi, min == null ? undefined : Number(min)));
  }
}
