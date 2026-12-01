/*
 * API token types, written by hand to mirror `server/crates/tasky-api` from PR #10
 * (api-tokens-openapi). TODO: once #10 is merged, regenerate `tasky-api.ts` and replace this file
 * with the generated `ApiToken`, `CreateApiTokenRequest`, `CreateApiTokenResponse`, `SessionKind`,
 * `Session.kind`/`Session.read_only` and `ErrorCode.ReadOnlyToken`.
 */
import type { Session as BaseSession } from './tasky-api';

export enum SessionKind {
	/** Signed in with username and password (the app). */
	Device = 'device',
	/** An API token for scripts and LLM tools (`POST /api/v1/tokens`). */
	Api = 'api',
}

/** `Session` as servers with API tokens send it. */
export interface Session extends BaseSession {
	/**
	 * `device` for an app sign-in, `api` for an API token (named by `device_name`).
	 * Missing on servers from before API tokens, which means `device`.
	 */
	kind?: SessionKind;
	/** True for a read-only API token. Missing on servers from before API tokens. */
	read_only?: boolean;
}

/**
 * `POST /api/v1/tokens`: creates an API token for scripts and LLM tools. Needs a signed-in
 * device session; API tokens can't create tokens.
 */
export interface CreateApiTokenRequest {
	/** What the token is for, e.g. "Claude recipe import". 1–100 characters. */
	name: string;
	/** A read-only token can read everything but change nothing. Defaults to false. */
	read_only?: boolean;
}

/** An API token (without its secret). Item of `GET /api/v1/tokens`. */
export interface ApiToken {
	id: string;
	name: string;
	read_only: boolean;
	created_at_ms: number;
	/** Last use, to the hour. */
	last_seen_at_ms: number;
}

/** Returned once by `POST /api/v1/tokens`. The server only keeps a hash of `token`. */
export interface CreateApiTokenResponse {
	/** Bearer token: send it as `Authorization: Bearer <token>`. Starts with `tsk_a_`. */
	token: string;
	api_token: ApiToken;
}

/** `ErrorCode.ReadOnlyToken`: a read-only API token tried to change something (HTTP 403). */
export const READ_ONLY_TOKEN_ERROR = 'read_only_token';
