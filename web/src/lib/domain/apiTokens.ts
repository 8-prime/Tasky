import { SessionKind, type ApiToken, type Session } from '../api/tasky-api';

/** Longest token name the server accepts. */
export const MAX_TOKEN_NAME = 100;

/** Where scripts and LLM tools learn the REST API. */
export const REST_API_DOCS_URL = 'https://github.com/8-prime/Tasky/blob/main/docs/API.md#rest-api-for-scripts-and-llms';

/** The server records a token's last use to the hour. */
const HOUR_MS = 60 * 60 * 1000;
const DAY_MS = 24 * HOUR_MS;

/** Signed-in devices only: API tokens have their own section. Sessions without `kind` are devices. */
export function deviceSessions<T extends Pick<Session, 'kind'>>(sessions: T[]): T[] {
  return sessions.filter((s) => s.kind !== SessionKind.Api);
}

/** Newest first, like the server sends them. */
export function sortTokens(tokens: ApiToken[]): ApiToken[] {
  return [...tokens].sort((a, b) => b.created_at_ms - a.created_at_ms || a.name.localeCompare(b.name));
}

/**
 * How long ago [ms] was, at the server's hour resolution: "within the last hour",
 * "3 hours ago", "yesterday", "5 days ago", "2 months ago", "last year".
 */
export function relativeTime(ms: number, now: number, locale?: string): string {
  const diff = Math.max(0, now - ms);
  if (diff < HOUR_MS) return 'within the last hour';
  const rtf = new Intl.RelativeTimeFormat(locale, { numeric: 'auto' });
  if (diff < DAY_MS) return rtf.format(-Math.floor(diff / HOUR_MS), 'hour');
  const days = Math.floor(diff / DAY_MS);
  if (days < 30) return rtf.format(-days, 'day');
  if (days < 365) return rtf.format(-Math.floor(days / 30), 'month');
  return rtf.format(-Math.floor(days / 365), 'year');
}

/**
 * "Last used …" for a token. The server sets `last_seen_at_ms` to the creation time and moves it
 * at most once an hour, so an unchanged value means no use was recorded after creation.
 */
export function lastUsed(token: Pick<ApiToken, 'created_at_ms' | 'last_seen_at_ms'>, now: number, locale?: string): string {
  if (token.last_seen_at_ms <= token.created_at_ms) return 'no use recorded yet';
  return `last used ${relativeTime(token.last_seen_at_ms, now, locale)}`;
}

/** The trimmed name, or why it can't be used. */
export function validateTokenName(name: string): { ok: true; name: string } | { ok: false; error: string } {
  const trimmed = name.trim();
  if (!trimmed) return { ok: false, error: 'Give the token a name.' };
  if ([...trimmed].length > MAX_TOKEN_NAME) return { ok: false, error: `At most ${MAX_TOKEN_NAME} characters.` };
  return { ok: true, name: trimmed };
}

/** A ready-to-paste request that lists the household's meals with [token]. */
export function curlExample(origin: string, householdId: string, token: string): string {
  return `curl -H "Authorization: Bearer ${token}" ${origin.replace(/\/+$/, '')}/api/v1/households/${householdId}/meals`;
}
