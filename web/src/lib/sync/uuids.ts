import { sha1 } from './sha1';

/** Namespace for contribution IDs derived from plan entries (docs/API.md). */
export const CONTRIBUTION_NAMESPACE = '6d1f3c2a-9b8e-4f6d-a1c3-5e7b9d2f4a10';

function toHex(bytes: Uint8Array): string {
  let s = '';
  for (const b of bytes) s += b.toString(16).padStart(2, '0');
  return `${s.slice(0, 8)}-${s.slice(8, 12)}-${s.slice(12, 16)}-${s.slice(16, 20)}-${s.slice(20, 32)}`;
}

function parse(uuid: string): Uint8Array {
  const hex = uuid.replace(/-/g, '');
  if (!/^[0-9a-fA-F]{32}$/.test(hex)) throw new Error(`invalid UUID: ${uuid}`);
  const out = new Uint8Array(16);
  for (let i = 0; i < 16; i++) out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  return out;
}

let lastMs = 0;

/**
 * Time-ordered random UUID (RFC 9562 version 7). Without [nowMs], ids made by this page are
 * strictly increasing: a second id in the same millisecond takes the next one. Lists ordered by
 * id (a meal's ingredients) then keep the order things were added in, even within one batch.
 */
export function v7(nowMs?: number): string {
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  let ms = nowMs ?? (lastMs = Math.max(Date.now(), lastMs + 1));
  for (let i = 5; i >= 0; i--) {
    bytes[i] = ms % 256;
    ms = Math.floor(ms / 256);
  }
  bytes[6] = (bytes[6] & 0x0f) | 0x70;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  return toHex(bytes);
}

/** Name-based UUID (RFC 9562 version 5, SHA-1). */
export function v5(namespace: string, name: string): string {
  const ns = parse(namespace);
  const nameBytes = new TextEncoder().encode(name);
  const input = new Uint8Array(ns.length + nameBytes.length);
  input.set(ns);
  input.set(nameBytes, ns.length);
  const hash = sha1(input).slice(0, 16);
  hash[6] = (hash[6] & 0x0f) | 0x50;
  hash[8] = (hash[8] & 0x3f) | 0x80;
  return toHex(hash);
}

/** `uuidv5(CONTRIBUTION_NAMESPACE, "<plan_entry_id>:<meal_ingredient_id>")`. */
export function contributionId(planEntryId: string, mealIngredientId: string): string {
  return v5(CONTRIBUTION_NAMESPACE, `${planEntryId.toLowerCase()}:${mealIngredientId.toLowerCase()}`);
}
