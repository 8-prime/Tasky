/**
 * Running kitchen timers, kept at module level so they keep going while you move around the
 * app (not across a reload). Rendered by `TimerBar.svelte` in cooking mode and by
 * `TimerDock.svelte` everywhere else.
 */
import {
  extendTimer,
  isDue,
  pauseTimer,
  remainingMs,
  resumeTimer,
  startTimer,
  type KitchenTimer,
} from './domain/kitchenTimers';

const TICK_MS = 250;

class KitchenTimers {
  list = $state<KitchenTimer[]>([]);
  /** Updated every tick while something runs, so remaining times re-render. */
  now = $state(Date.now());
  /** Finished timers still waiting to be acknowledged. */
  ringing = $derived(this.list.filter((t) => t.finished));

  private seq = 0;
  private interval: ReturnType<typeof setInterval> | undefined;
  private wake: ReturnType<typeof setTimeout> | undefined;
  private audio: AudioContext | undefined;
  private beeping: ReturnType<typeof setInterval> | undefined;
  private askedPermission = false;

  constructor() {
    if (typeof document !== 'undefined') document.addEventListener('visibilitychange', () => this.tick());
  }

  remaining(t: KitchenTimer): number {
    return remainingMs(t, this.now);
  }

  /** Called from a click, so audio can be unlocked and notification permission asked for. */
  start(name: string, seconds: number, mealId: string) {
    this.unlockAudio();
    this.askPermission();
    const t = startTimer(`timer-${++this.seq}`, name, mealId, seconds, Date.now());
    this.list = [...this.list, t];
    this.tick();
  }

  pause(id: string) {
    this.update(id, (t) => pauseTimer(t, Date.now()));
  }

  resume(id: string) {
    this.update(id, (t) => resumeTimer(t, Date.now()));
  }

  addMinute(id: string) {
    this.unlockAudio();
    this.update(id, (t) => extendTimer(t, Date.now()));
  }

  cancel(id: string) {
    this.list = this.list.filter((t) => t.id !== id);
    this.tick();
  }

  private update(id: string, f: (t: KitchenTimer) => KitchenTimer) {
    this.list = this.list.map((t) => (t.id === id ? f(t) : t));
    this.tick();
  }

  /** Re-checks every timer against the clock and keeps ticking only while one runs. */
  private tick = () => {
    const now = Date.now();
    this.now = now;
    const due = this.list.filter((t) => isDue(t, now));
    if (due.length) {
      this.list = this.list.map((t) => (isDue(t, now) ? { ...t, finished: true, endsAt: null, leftMs: 0 } : t));
      for (const t of due) this.notify(t);
    }
    const running = this.list.filter((t) => t.endsAt != null);
    if (running.length && !this.interval) this.interval = setInterval(this.tick, TICK_MS);
    if (!running.length && this.interval) {
      clearInterval(this.interval);
      this.interval = undefined;
    }
    // Background tabs may throttle the interval; one timeout aimed at the next end helps ring on time.
    clearTimeout(this.wake);
    const next = Math.min(...running.map((t) => t.endsAt!));
    if (Number.isFinite(next)) this.wake = setTimeout(this.tick, Math.max(0, next - now) + 20);
    this.syncBeeping();
  };

  private notify(t: KitchenTimer) {
    if (typeof Notification === 'undefined' || Notification.permission !== 'granted') return;
    try {
      const n = new Notification(`⏰ ${t.name || 'Timer'} is done`, { tag: t.id, body: 'Tasky kitchen timer' });
      n.onclick = () => {
        window.focus();
        n.close();
      };
    } catch {
      // Some browsers (Android Chrome) only allow notifications from a service worker.
    }
  }

  private askPermission() {
    if (this.askedPermission || typeof Notification === 'undefined') return;
    this.askedPermission = true;
    if (Notification.permission === 'default') void Notification.requestPermission().catch(() => {});
  }

  private unlockAudio() {
    const Ctx = window.AudioContext ?? (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (!Ctx) return;
    this.audio ??= new Ctx();
    if (this.audio.state === 'suspended') void this.audio.resume().catch(() => {});
  }

  /** Beeps every few seconds while a finished timer is unacknowledged (for at most a few minutes). */
  private syncBeeping() {
    const ringing = this.list.some((t) => t.finished);
    if (ringing && !this.beeping) {
      let rounds = 0;
      this.beep();
      this.beeping = setInterval(() => {
        if (++rounds >= 60) return this.stopBeeping();
        this.beep();
      }, 3000);
    } else if (!ringing) this.stopBeeping();
  }

  private stopBeeping() {
    clearInterval(this.beeping);
    this.beeping = undefined;
  }

  private beep() {
    const ctx = this.audio;
    if (!ctx) return;
    if (ctx.state === 'suspended') void ctx.resume().catch(() => {});
    const t0 = ctx.currentTime + 0.02;
    for (let i = 0; i < 3; i++) {
      const at = t0 + i * 0.28;
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = 'sine';
      osc.frequency.value = 880;
      gain.gain.setValueAtTime(0.0001, at);
      gain.gain.exponentialRampToValueAtTime(0.35, at + 0.02);
      gain.gain.exponentialRampToValueAtTime(0.0001, at + 0.2);
      osc.connect(gain).connect(ctx.destination);
      osc.start(at);
      osc.stop(at + 0.22);
    }
  }
}

export const timers = new KitchenTimers();
