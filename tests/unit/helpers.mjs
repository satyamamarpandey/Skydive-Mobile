// Shared test doubles. FakeSurface implements the Surface interface of
// docs/ARCHITECTURE.md 2.1 so agent.js can be tested end to end in Node.

import { appName } from '../../js/apps.js';

export class FakeSurface {
  /**
   * opts.app: app in front ('home', 'shop', ...)
   * opts.elements: raw element table (with app, risk, opens, sens ...)
   * opts.resolve(cmd, n): override of resolve(); n counts the calls
   */
  constructor({ app = 'home', elements = [], resolve = null, kind = 'phone', width = 360, height = 720 } = {}) {
    this.app = app;
    this.elements = elements;
    this.resolveOverride = resolve;
    this.kind = kind;
    this.width = width;
    this.height = height;
    this.executed = [];
    this.resolveCalls = 0;
    this.homed = 0;
    this.nextApp = null; // when set, execute() moves the phone here (simulates a missed guard)
    this.appKey = '';
  }

  snapshot() {
    if (this.kind === 'photo') return { kind: 'photo', width: this.width, height: this.height };
    return { kind: 'phone', width: this.width, height: this.height, app: appName(this.app), appId: this.app, elements: this.elements.map((e) => ({ ...e })) };
  }

  currentApp() { return this.kind === 'photo' ? this.appKey : this.app; }

  resolve(cmd) {
    const n = this.resolveCalls++;
    if (this.resolveOverride) return this.resolveOverride(cmd, n);
    const el = cmd.args?.element ? this.elements.find((e) => e.id === cmd.args.element.id) : null;
    return el ? { ...el } : null;
  }

  execute(cmd, opts = {}) {
    this.executed.push({ cmd, opts });
    if (this.nextApp) this.app = this.nextApp;
    return { ok: true, text: 'ok' };
  }

  home() { this.homed++; this.app = 'home'; }
  elementAt() { return null; }
  focused() { return null; }
  image() { return { dataUrl: 'data:image/png;base64,AAAA' }; }
}

export function memoryStorage(seed = {}) {
  const m = new Map(Object.entries(seed));
  return {
    m,
    getItem: (k) => (m.has(k) ? m.get(k) : null),
    setItem: (k, v) => { m.set(k, String(v)); },
    removeItem: (k) => { m.delete(k); },
  };
}

/** A scripted model: each call returns the next reply, as a few chunks. */
export function scripted(replies, calls = []) {
  let i = 0;
  return async function* streamImpl(cfg, req) {
    calls.push(req);
    const text = replies[Math.min(i++, replies.length - 1)];
    for (let k = 0; k < text.length; k += 9) yield text.slice(k, k + 9);
  };
}
