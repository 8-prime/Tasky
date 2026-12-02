import { describe, expect, it } from 'vitest';
import { CONTRIBUTION_NAMESPACE, contributionId, v5, v7 } from './uuids';
import { sha1 } from './sha1';

const hex = (b: Uint8Array) => Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('');

describe('Uuids', () => {
  it('contribution id matches the server test vector', () => {
    expect(contributionId('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002')).toBe(
      '79f48edd-396a-5e27-b339-9c3997d57a61',
    );
    expect(CONTRIBUTION_NAMESPACE).toBe('6d1f3c2a-9b8e-4f6d-a1c3-5e7b9d2f4a10');
    // IDs are compared lowercase, like the Android app does.
    expect(contributionId('00000000-0000-0000-0000-00000000000A', 'X')).toBe(contributionId('00000000-0000-0000-0000-00000000000a', 'x'));
  });

  it('v5 matches the RFC example', () => {
    // RFC 9562 Appendix A.4: DNS namespace, "www.example.com".
    expect(v5('6ba7b810-9dad-11d1-80b4-00c04fd430c8', 'www.example.com')).toBe('2ed6657d-e927-568b-95e1-2665a8aea6a2');
  });

  it('v7 has version, variant and time order', () => {
    const a = v7(1_700_000_000_000);
    const b = v7(1_700_000_000_001);
    expect(a[14]).toBe('7');
    expect('89ab').toContain(a[19]);
    expect(a < b).toBe(true);
    expect(a.startsWith('018bcfe5-6800-7')).toBe(true);
    expect(v7(5)).not.toBe(v7(5));
  });

  it('sha1 matches known digests', () => {
    const enc = (s: string) => new TextEncoder().encode(s);
    expect(hex(sha1(enc('')))).toBe('da39a3ee5e6b4b0d3255bfef95601890afd80709');
    expect(hex(sha1(enc('abc')))).toBe('a9993e364706816aba3e25717850c26c9cd0d89d');
    expect(hex(sha1(enc('a'.repeat(1000))))).toBe('291e9a6c66994949b57ba5e650361e98fc36b1ba');
    expect(hex(sha1(enc('abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq')))).toBe(
      '84983e441c3bd26ebaae4aa1f95129e5e54670f1',
    );
  });

  it('makes increasing v7 ids within the same millisecond', () => {
    const ids = Array.from({ length: 50 }, () => v7());
    expect([...ids].sort()).toEqual(ids);
  });
});
