// The AuthLatch (docs/ACCOUNTS-SPEC.md 5): one per page. Held while a sign-in, sign-up, reset, account, deletion or
// second-factor screen is open, and while a Google or Apple credential request is in flight (plus a short grace after it
// returns, so a late tap cannot land on the result).
//
// While it is held nothing acts (the web reads it in js/app.js, phase W3b: it is the web's ActionHold), and a sign-in result
// is accepted only now (AC7, AC8). It carries no account state: it can only say "an account screen is open".
//
// This file imports nothing. It is loaded with the account code, so without account code nothing can hold it.

export const GRACE_MS = 2000;

/**
 * createAuthLatch({ setTimeout, clearTimeout }). acquire(reason) -> a handle; handle.release({ graceMs }) lets go, once
 * (a second call does nothing). held() is true while any handle is held or a grace period is running.
 */
export function createAuthLatch({ setTimeout: st = globalThis.setTimeout.bind(globalThis), clearTimeout: ct = globalThis.clearTimeout.bind(globalThis) } = {}) {
  const live = new Set(); // handles currently held
  const graces = new Set(); // timers of released handles that are still in their grace period
  const listeners = new Set();
  let last = false;
  const emit = () => {
    const now = live.size > 0 || graces.size > 0;
    if (now === last) return;
    last = now;
    for (const fn of [...listeners]) { try { fn(now); } catch { /* a listener must not break the latch */ } }
  };
  return {
    acquire(reason = 'account') {
      const handle = {
        reason: String(reason),
        release({ graceMs = 0 } = {}) {
          if (!live.delete(handle)) return;
          if (graceMs > 0) {
            const timer = st(() => { graces.delete(timer); emit(); }, graceMs);
            graces.add(timer);
          }
          emit();
        },
      };
      live.add(handle);
      emit();
      return handle;
    },
    held: () => live.size > 0 || graces.size > 0,
    /** Reasons of the handles held right now (for tests and the UI's own bookkeeping; no account data). */
    reasons: () => [...live].map((h) => h.reason),
    onChange(fn) { listeners.add(fn); return () => listeners.delete(fn); },
    /** Test and shutdown helper: drops every handle and grace timer. */
    reset() { for (const t of graces) ct(t); graces.clear(); live.clear(); emit(); },
  };
}

/** The page's one latch. js/app.js reads it (W3b); the account screens hold it. */
export const authLatch = createAuthLatch();
