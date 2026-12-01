import { describe, expect, it } from 'vitest';
import { SessionKind, type ApiToken } from '../api/tasky-api';
import { curlExample, deviceSessions, lastUsed, relativeTime, sortTokens, validateTokenName } from './apiTokens';

const HOUR = 60 * 60 * 1000;
const DAY = 24 * HOUR;
const NOW = Date.UTC(2026, 11, 1, 12);

describe('deviceSessions', () => {
  it('drops API tokens and keeps devices, including ones from servers without kind', () => {
    const sessions = [
      { id: 'a', kind: SessionKind.Device },
      { id: 'b', kind: SessionKind.Api },
      { id: 'c' },
      { id: 'd', kind: undefined },
    ];
    expect(deviceSessions(sessions).map((s) => s.id)).toEqual(['a', 'c', 'd']);
  });
});

describe('sortTokens', () => {
  it('puts the newest first without changing the input', () => {
    const t = (id: string, created: number): ApiToken => ({ id, name: id, read_only: false, created_at_ms: created, last_seen_at_ms: created });
    const input = [t('old', 1), t('new', 3), t('mid', 2)];
    expect(sortTokens(input).map((x) => x.id)).toEqual(['new', 'mid', 'old']);
    expect(input[0].id).toBe('old');
  });
});

describe('relativeTime', () => {
  it('uses the server’s hour resolution', () => {
    expect(relativeTime(NOW, NOW, 'en')).toBe('within the last hour');
    expect(relativeTime(NOW - 59 * 60 * 1000, NOW, 'en')).toBe('within the last hour');
    expect(relativeTime(NOW - HOUR, NOW, 'en')).toBe('1 hour ago');
    expect(relativeTime(NOW - 5.5 * HOUR, NOW, 'en')).toBe('5 hours ago');
  });

  it('switches to days, months and years', () => {
    expect(relativeTime(NOW - DAY, NOW, 'en')).toBe('yesterday');
    expect(relativeTime(NOW - 6 * DAY, NOW, 'en')).toBe('6 days ago');
    expect(relativeTime(NOW - 30 * DAY, NOW, 'en')).toBe('last month');
    expect(relativeTime(NOW - 95 * DAY, NOW, 'en')).toBe('3 months ago');
    expect(relativeTime(NOW - 365 * DAY, NOW, 'en')).toBe('last year');
    expect(relativeTime(NOW - 800 * DAY, NOW, 'en')).toBe('2 years ago');
  });

  it('treats times slightly in the future (clock skew) as now', () => {
    expect(relativeTime(NOW + 5 * 60 * 1000, NOW, 'en')).toBe('within the last hour');
  });
});

describe('lastUsed', () => {
  it('says no use was recorded while last seen is still the creation time', () => {
    expect(lastUsed({ created_at_ms: NOW - 3 * DAY, last_seen_at_ms: NOW - 3 * DAY }, NOW, 'en')).toBe('no use recorded yet');
  });

  it('shows the last use relative to now', () => {
    expect(lastUsed({ created_at_ms: NOW - 3 * DAY, last_seen_at_ms: NOW - 2 * HOUR }, NOW, 'en')).toBe('last used 2 hours ago');
  });
});

describe('validateTokenName', () => {
  it('trims and accepts 1–100 characters', () => {
    expect(validateTokenName('  Recipe importer ')).toEqual({ ok: true, name: 'Recipe importer' });
    expect(validateTokenName('x'.repeat(100))).toEqual({ ok: true, name: 'x'.repeat(100) });
  });

  it('refuses empty and too long names', () => {
    expect(validateTokenName('   ').ok).toBe(false);
    expect(validateTokenName('x'.repeat(101)).ok).toBe(false);
  });

  it('counts characters, not UTF-16 units', () => {
    expect(validateTokenName('🍝'.repeat(100)).ok).toBe(true);
  });
});

describe('curlExample', () => {
  it('lists the household’s meals at this origin', () => {
    expect(curlExample('https://tasky.example.com/', 'hh-1', 'tsk_a_secret')).toBe(
      'curl -H "Authorization: Bearer tsk_a_secret" https://tasky.example.com/api/v1/households/hh-1/meals',
    );
  });
});
