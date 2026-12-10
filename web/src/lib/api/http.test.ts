import { describe, expect, it } from 'vitest';
import { Api, ApiError, IncompatibleError, evaluate, parseJson, toJson, type Compatibility } from './http';
import { ErrorCode } from './tasky-api';

const info = (api: number, min?: number) => JSON.stringify({ name: 'tasky', version: '0.1.0', api_version: api, min_client_api_version: min ?? null, server_time_ms: 1 });

function server(routes: Record<string, () => Response>) {
  const calls: Array<{ path: string; init: RequestInit }> = [];
  const fetchImpl = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const path = String(input).replace('/api/v1', '');
    calls.push({ path, init: init ?? {} });
    const route = routes[path];
    return route ? route() : new Response('', { status: 404 });
  }) as typeof fetch;
  return { calls, fetchImpl };
}

const versioned = (body: string, status = 200, api = 5, min = 5) =>
  new Response(body, { status, headers: { 'x-tasky-server-api-version': String(api), 'x-tasky-min-client-api-version': String(min) } });

describe('versions', () => {
  it('evaluates like the app', () => {
    expect(evaluate(5, 5)).toBe('ok');
    expect(evaluate(5, 3)).toBe('ok');
    expect(evaluate(6, 6)).toBe('app_outdated');
    // Version 5 brought expense lines; an older server doesn't know them, and balances need them.
    expect(evaluate(4, 3)).toBe('server_outdated');
    expect(evaluate(1, undefined)).toBe('server_outdated');
    expect(evaluate(6, undefined)).toBe('ok');
  });
});

describe('Api', () => {
  it('checks server-info first, then sends the version header and token', async () => {
    const { calls, fetchImpl } = server({ '/server-info': () => versioned(info(5, 5)), '/me': () => versioned('{"ok":true}') });
    const api = new Api({}, '/api/v1', fetchImpl);
    api.token = 'tsk_s_abc';
    expect(await api.request('GET', '/me')).toEqual({ ok: true });
    expect(calls.map((c) => c.path)).toEqual(['/server-info', '/me']);
    const headers = calls[1].init.headers as Record<string, string>;
    expect(headers['x-tasky-api-version']).toBe('5');
    expect(headers.authorization).toBe('Bearer tsk_s_abc');
  });

  it('stops before talking to a server that needs a newer client', async () => {
    const seen: Compatibility[] = [];
    const { calls, fetchImpl } = server({ '/server-info': () => versioned(info(6, 6), 200, 6, 6) });
    const api = new Api({ onCompatibility: (c) => seen.push(c) }, '/api/v1', fetchImpl);
    await expect(api.request('GET', '/me')).rejects.toBeInstanceOf(IncompatibleError);
    expect(calls).toHaveLength(1);
    expect(seen.at(-1)).toBe('app_outdated');
  });

  it('notices a server update from response headers and a 426', async () => {
    const seen: Compatibility[] = [];
    const { fetchImpl } = server({
      '/server-info': () => versioned(info(5, 5)),
      '/me': () => versioned(JSON.stringify({ error: 'client_outdated', message: 'update' }), 426, 6, 6),
    });
    const api = new Api({ onCompatibility: (c) => seen.push(c) }, '/api/v1', fetchImpl);
    await expect(api.request('GET', '/me')).rejects.toBeInstanceOf(ApiError);
    expect(api.compatibility).toBe('app_outdated');
  });

  it('reports an ended session', async () => {
    let signedOut = 0;
    const { fetchImpl } = server({
      '/server-info': () => versioned(info(5, 5)),
      '/me': () => versioned(JSON.stringify({ error: 'unauthorized', message: 'no' }), 401),
      '/auth/login': () => versioned(JSON.stringify({ error: 'invalid_credentials', message: 'wrong' }), 401),
    });
    const api = new Api({ onUnauthorized: () => signedOut++ }, '/api/v1', fetchImpl);
    await expect(api.request('GET', '/me')).rejects.toMatchObject({ status: 401, code: ErrorCode.Unauthorized });
    expect(signedOut).toBe(1);
    // A wrong password while signing in is not a lost session.
    await expect(api.request('POST', '/auth/login', {}, false)).rejects.toMatchObject({ code: ErrorCode.InvalidCredentials });
    expect(signedOut).toBe(1);
  });

  it('uploads a photo as is and reads the JSON answer', async () => {
    const { calls, fetchImpl } = server({
      '/server-info': () => versioned(info(5, 5)),
      '/households/h/receipts/parse': () => versioned('{"currency":"EUR","total_minor":100,"lines":[],"merchant":null}'),
    });
    const api = new Api({}, '/api/v1', fetchImpl);
    api.token = 'tsk_s_abc';
    const photo = new Blob(['jpeg'], { type: 'image/jpeg' });
    expect(await api.upload('/households/h/receipts/parse', photo, 'image/jpeg')).toEqual({ currency: 'EUR', total_minor: 100, lines: [] });
    const { init } = calls[1];
    expect(init.method).toBe('POST');
    expect(init.body).toBe(photo);
    const headers = init.headers as Record<string, string>;
    expect(headers['content-type']).toBe('image/jpeg');
    expect(headers.authorization).toBe('Bearer tsk_s_abc');
  });

  it('reports upload errors with their code, and cancelling as such', async () => {
    const { fetchImpl } = server({
      '/server-info': () => versioned(info(5, 5)),
      '/bad': () => versioned(JSON.stringify({ error: 'provider_credits_exhausted', message: 'no credits' }), 422),
    });
    const api = new Api({}, '/api/v1', fetchImpl);
    await expect(api.upload('/bad', new Blob(['x']), 'image/jpeg')).rejects.toMatchObject({ status: 422, code: ErrorCode.ProviderCreditsExhausted });

    const abort = new AbortController();
    const hanging = new Api({}, '/api/v1', (async (input: RequestInfo | URL, init?: RequestInit) => {
      if (String(input).endsWith('/server-info')) return versioned(info(5, 5));
      return new Promise<Response>((_, reject) => init?.signal?.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError'))));
    }) as typeof fetch);
    const pending = hanging.upload('/slow', new Blob(['x']), 'image/jpeg', abort.signal);
    await Promise.resolve();
    setTimeout(() => abort.abort(), 0);
    await expect(pending).rejects.toMatchObject({ name: 'AbortError' });
  });

  it('maps null and undefined between the wire and the generated types', () => {
    expect(parseJson<{ a?: string; b: number }>('{"a":null,"b":1}')).toEqual({ b: 1 });
    expect(toJson({ type: 'unit', value: undefined })).toBe('{"type":"unit","value":null}');
  });
});
