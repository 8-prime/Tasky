/**
 * Keeps the screen on until the returned function is called (Screen Wake Lock API). The browser
 * drops the lock when the tab is hidden, so it is requested again when the tab comes back.
 * Does nothing where the API is missing or refused.
 */
export function keepScreenOn(): () => void {
  const api = (navigator as Navigator & { wakeLock?: { request(type: 'screen'): Promise<WakeLockSentinel> } }).wakeLock;
  if (!api) return () => {};
  let sentinel: WakeLockSentinel | undefined;
  let active = true;

  const acquire = async () => {
    if (!active || document.visibilityState !== 'visible' || (sentinel && !sentinel.released)) return;
    try {
      const s = await api.request('screen');
      if (active) sentinel = s;
      else void s.release();
    } catch {
      // Refused (battery saver, permissions policy): cooking mode works without it.
    }
  };
  const onVisible = () => void acquire();

  void acquire();
  document.addEventListener('visibilitychange', onVisible);
  return () => {
    active = false;
    document.removeEventListener('visibilitychange', onVisible);
    void sentinel?.release().catch(() => {});
    sentinel = undefined;
  };
}
