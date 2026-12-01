import type { AuthResponse, Household, User } from './api/tasky-api';

/** What's kept in localStorage while signed in. */
export interface Session {
  token: string;
  user: User;
  household: Household;
}

const KEY = 'tasky.session';

export function loadSession(): Session | undefined {
  try {
    const raw = localStorage.getItem(KEY);
    if (!raw) return undefined;
    const s = JSON.parse(raw) as Session;
    return s.token && s.user?.id && s.household?.id ? s : undefined;
  } catch {
    return undefined;
  }
}

export function saveSession(s: Session | undefined): void {
  if (s) localStorage.setItem(KEY, JSON.stringify(s));
  else localStorage.removeItem(KEY);
}

export function sessionFrom(res: AuthResponse): Session {
  const household = res.households[0];
  if (!household) throw new Error('This account isn’t in a household.');
  return { token: res.session_token, user: res.user, household };
}

/** "Firefox on Linux": how this browser shows up in the account's list of sessions. */
export function deviceName(ua: string = navigator.userAgent): string {
  const browser = /Edg\//.test(ua)
    ? 'Edge'
    : /OPR\//.test(ua)
      ? 'Opera'
      : /Firefox\//.test(ua)
        ? 'Firefox'
        : /Chrome\//.test(ua)
          ? 'Chrome'
          : /Safari\//.test(ua)
            ? 'Safari'
            : 'Browser';
  const os = /Windows/.test(ua)
    ? 'Windows'
    : /Android/.test(ua)
      ? 'Android'
      : /iPhone|iPad/.test(ua)
        ? 'iOS'
        : /Mac OS X/.test(ua)
          ? 'macOS'
          : /CrOS/.test(ua)
            ? 'ChromeOS'
            : /Linux/.test(ua)
              ? 'Linux'
              : undefined;
  return `Web · ${browser}${os ? ` on ${os}` : ''}`;
}
