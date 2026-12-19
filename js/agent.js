// The planner loop (Freefall's brain/loop.py, for one screen in a browser).
//
// Each turn: read the screen, reduce it to the model view the permissions
// allow, send it with the task, stream the reply, and run every command line
// the moment its newline arrives, through the safety gate and the current
// mode. Fresh screen next turn, until `done`, a stop, a permission refusal
// (which ends the run), or the turn limit.

import { LineParser, MUTATING, SHOW_VERBS, targetPoint } from './commands.js';
import { gate, describeParts, describeI18n } from './safety.js';
import { systemPrompt, turnMessage, omitElementTable } from './prompt.js';
import { InstantMatcher } from './instant.js';
import { demoPlan, demoStream } from './demo.js';
import { stream as providerStream } from './providers.js';
import { viewScreen, accessSummary, appEnabled, can, canGuide } from './permissions.js';
import { appName } from './apps.js';
import { fold, displayText } from './textnorm.js';
import * as auditLog from './audit.js';
import { auditDescribe } from './audit.js';

export const MAX_TURNS = 8;
export const MAX_COMMANDS_PER_TURN = 14;
export const MAX_CONFIRMS_PER_RUN = 3;
export const TOUCH_LINE = 'the user touched the screen; look at it again';
const PAUSED = Symbol('paused');

class Stopped extends Error {
  constructor() {
    super('stopped');
    this.name = 'Stopped';
  }
}

/** True when `text` already appears in the user's own words (after folding), so the model added nothing. */
export function containedIn(text, task) {
  const t = fold(text);
  return !t || fold(task).includes(t);
}

/** What the user approved, to compare with what is under the command now. */
export function signature(t) {
  return t ? [t.app, t.role, t.name, t.risk, t.opens].join('|') : '';
}

export class Agent {
  /**
   * surface: {snapshot(), currentApp(), resolve(cmd), execute(cmd, opts), home(),
   *           elementAt(x, y), focused(), image()}
   * overlay: {moveTo, setState, setLabel, draw, pulse, clear, setSize} (optional)
   * ui: {state, step, say, answer, done, error, blocked, confirm(cmd, decision, target) -> Promise<bool>}
   * config(): {provider, model, key, baseUrl, language}
   * policy(): the permissions object, read fresh for every command (null fails closed).
   */
  constructor({ surface, overlay, ui = {}, config, streamImpl, pace = 260, fly = 180, policy = () => null, audit = auditLog }) {
    this.surface = surface;
    this.overlay = overlay;
    this.ui = ui;
    this.config = config;
    this.streamImpl = streamImpl || providerStream;
    this.pace = pace; // ms to wait after a command
    this.fly = fly; // ms the companion takes to fly to a target (0: no animation)
    this.policy = policy;
    this.audit = audit;
    this.instant = new InstantMatcher();
    this.running = false;
    this.paused = false;
  }

  setSurface(surface) {
    this.surface = surface;
  }

  stop() {
    if (!this.running) return;
    this.stopped = true;
    this.abort?.abort();
    this.turnAbort?.abort();
    this._rejectConfirm?.();
    this._wake?.(); // Stop works while paused (I9)
  }

  /**
   * Pause (P1-11): nothing new runs until resume(). A pending confirmation is cancelled first and
   * counts as "the screen changed", not as a decline.
   */
  pause(reason = 'touch') {
    if (!this.running || this.paused || this.stopped) return false;
    this.paused = true;
    this.pauseReason = reason;
    this._cancelConfirm?.();
    this.ui.cancelConfirm?.();
    this.ui.paused?.(true, reason);
    return true;
  }

  /** Never automatic. Drops the rest of the current turn and starts the next one on a fresh snapshot. */
  resume() {
    if (!this.paused) return false;
    this.paused = false;
    this._discard = true;
    this._touched = true;
    this.turnAbort?.abort();
    this.ui.paused?.(false, this.pauseReason);
    this._wake?.();
    return true;
  }

  async _whenResumed() {
    while (this.paused && !this.stopped) await new Promise((r) => { this._wake = r; });
    this._wake = null;
    this._check();
  }

  _check() {
    if (this.stopped) throw new Stopped();
  }

  async _sleep(ms) {
    if (!ms) return;
    await new Promise((r) => setTimeout(r, ms));
    this._check();
  }

  _state(s, label) {
    this.overlay?.setState(s, label);
    this.ui.state?.(s, label);
  }

  _policy() {
    try { return this.policy(); } catch { return null; }
  }

  _newTurn() {
    return { results: [], acted: 0, done: null, count: 0, refused: 0, ran: 0, refusedInGuide: 0, failed: null, lastRefusal: '' };
  }

  _record(entry) {
    try { this.audit?.record?.({ surface: this.kind, ...entry }); } catch { /* the log is best effort */ }
  }

  /** Runs one request. Resolves to a summary {ok, summary, turns, commands, instant, blocked?}. */
  async run(task, { mode = 'drive', intent = null } = {}) {
    if (this.running) throw new Error('A task is already running');
    this.running = true;
    this.stopped = false;
    this.abort = new AbortController();
    this.mode = mode;
    this.task = task;
    this.intent = intent;
    this.notes = [];
    this.executed = []; // the say, answer and show commands that ran (what "Save guide" keeps, P3-1)
    this.blocked = null;
    this.paused = false;
    this._discard = false;
    this._touched = false;
    this.confirms = 0;
    this.stats = { turns: 0, commands: 0, firstTokenMs: [], started: performance.now() };
    const result = { ok: true, summary: '', turns: 0, commands: 0, instant: false };
    try {
      const raw0 = this.surface.snapshot();
      this.kind = raw0.kind;

      // A screenshot needs a declared app before anything leaves the device.
      if (raw0.kind === 'photo') {
        const key = this.surface.currentApp?.() ?? '';
        if (!canGuide(this._policy(), key)) {
          const cam = key === '@camera';
          this.blocked = cam
            ? { app: key, cap: 'camera', code: 'perm:camera', reason: 'The live camera is off. Turn it on in Apps & permissions.' }
            : { app: key || '', cap: 'screenshot', code: 'perm:photo', reason: key ? 'Screenshots from that app are not permitted. Turn it on in Apps & permissions.' : 'First tell me which app this screenshot is from.' };
          this._record({ kind: 'run', app: key || '', outcome: 'refused', code: this.blocked.code, desc: cam ? 'Live camera task refused' : 'Screenshot task refused' });
          return this._blockedResult(result);
        }
      }

      const screen0 = viewScreen(raw0, this._policy());
      const instant = raw0.kind === 'phone' && mode !== 'guide' ? this.instant.match(task, raw0, { langs: this._cfgLangs() }) : null;
      if (instant) {
        result.instant = true;
        this._state('working', '');
        const parser = new LineParser({ elements: screen0.elements, bounds: raw0 });
        this.turn = this._newTurn();
        const cmds = [...parser.feed(instant), ...parser.flush()];
        for (let i = 0; i < cmds.length; i++) {
          await this._handle(cmds[i], { more: i < cmds.length - 1 });
          if (this.turn.done != null) break;
        }
        if (!this._touched) {
          this._summarise(result, mode);
          result.commands = this.stats.commands;
          return this._end(result);
        }
        this._discard = false; // touched during an instant command: carry on with the model on a fresh screen
      }

      const cfg = this.config();
      const history = [];
      let results = [];
      if (this._touched) { this._touched = false; results = [TOUCH_LINE]; }
      for (let turn = 0; turn < MAX_TURNS; turn++) {
        this._check();
        await this._whenResumed(); // never auto-resumes
        this._discard = false;
        if (this._touched) { this._touched = false; results = [...results, TOUCH_LINE]; }
        this.turnAbort = new AbortController();
        const turnSignal = this.turnAbort.signal;
        this.abort.signal.addEventListener('abort', () => this.turnAbort.abort(), { once: true });
        const raw = this.surface.snapshot();
        const policy = this._policy();
        const screen = viewScreen(raw, policy);
        this.overlay?.clear?.();
        this._state('thinking', '');
        for (const m of history) if (m.role === 'user') m.content = omitElementTable(m.content);
        const photoApp = raw.kind === 'photo' ? this._photoAppName(this.surface.currentApp?.() ?? '', policy) : '';
        history.push({
          role: 'user',
          content: turnMessage({ task, screen, turn, results, notes: this.notes, language: cfg.language, access: raw.kind === 'phone' ? accessSummary(policy) : '', photoApp }),
        });
        const parser = new LineParser({ elements: screen.elements || null, bounds: raw });
        this.turn = this._newTurn();
        let reply = '';
        const t0 = performance.now();
        let first = true;
        const chunks = cfg.provider === 'demo'
          ? demoStream(demoPlan({ task, intent: this.intent, screen, turn, mode, results }), { signal: turnSignal, delayMs: this.pace ? 12 : 0 })
          : this.streamImpl(
            { provider: cfg.provider, model: cfg.model, key: cfg.key, baseUrl: cfg.baseUrl },
            {
              system: systemPrompt(mode),
              messages: history,
              image: raw.kind === 'photo' ? this.surface.image() : null,
              signal: turnSignal,
              maxTokens: mode === 'guide' ? 1200 : 700,
            },
          );
        try {
        for await (const chunk of chunks) {
          this._check();
          if (this._discard) break;
          if (first) { this.stats.firstTokenMs.push(Math.round(performance.now() - t0)); first = false; }
          reply += chunk;
          const batch = parser.feed(chunk);
          for (let i = 0; i < batch.length; i++) {
            if (this.turn.count >= MAX_COMMANDS_PER_TURN) break;
            await this._handle(batch[i], { more: i < batch.length - 1 });
            if (this.turn.done != null) break;
          }
          if (this.turn.done != null || this.turn.count >= MAX_COMMANDS_PER_TURN) break;
        }
        } catch (e) {
          // Resume aborts the stream on purpose; anything else is a real failure.
          if (!(this._discard && !this.stopped && (e?.name === 'AbortError' || e?.name === 'Stopped'))) throw e;
        }
        if (this.turn.done == null && !this._discard) {
          const rest = parser.flush();
          for (let i = 0; i < rest.length; i++) { await this._handle(rest[i], { more: i < rest.length - 1 }); if (this.turn.done != null) break; }
        }
        this.stats.turns++;
        history.push({ role: 'assistant', content: reply.trim() || '(no commands)' });
        results = this.turn.results;

        if (this._touched && !this.blocked && !this.turn.failed && this.turn.done == null && turn < MAX_TURNS - 1) {
          this._touched = false;
          results = [...this.turn.results, TOUCH_LINE];
          continue;
        }
        if (this.blocked) break;
        if (this.turn.failed) { result.ok = false; result.summary = this.turn.failed; break; }
        if (this.turn.done != null) { result.summary = this.turn.done; if (this.turn.declined) result.ok = false; break; }
        if (this.turn.count === 0) {
          // Prose only: show it rather than looping on it.
          const prose = parser.prose.join(' ').slice(0, 600);
          if (prose) this.ui.say?.(prose);
          result.summary = prose ? 'answered' : 'the model wrote no commands';
          result.ok = !!prose;
          break;
        }
        // B2: every command that reached the gate was refused.
        if (this.turn.ran === 0 && this.turn.refused > 0) {
          result.ok = false;
          result.summary = this.turn.lastRefusal ? `blocked: ${this.turn.lastRefusal}` : 'nothing could run';
          break;
        }
        // Nothing on screen changed (Dry-run, Guide, or a turn that only
        // talked): another turn would see the same screen.
        if (mode !== 'drive' || this.turn.acted === 0) {
          result.summary = mode === 'dry-run' ? `dry run: planned ${this.stats.commands} steps, changed nothing` : 'finished';
          break;
        }
        if (turn === MAX_TURNS - 1) { result.summary = `stopped after ${MAX_TURNS} turns`; result.ok = false; }
      }
      result.turns = this.stats.turns;
      result.commands = this.stats.commands;
      if (this.blocked) return this._blockedResult(result);
      return this._end(result);
    } catch (e) {
      if (e.name === 'Stopped' || e.name === 'AbortError' || this.stopped) {
        result.ok = false;
        result.summary = 'stopped';
        this._state('paused', 'Stopped');
        this.ui.done?.(result);
        return result;
      }
      result.ok = false;
      result.summary = e.message || String(e);
      this._state('error', 'Error');
      this.ui.error?.(result.summary);
      return result;
    } finally {
      this.running = false;
      this.stats.totalMs = Math.round(performance.now() - this.stats.started);
    }
  }

  _cfgLangs() {
    try { return this.config()?.langs; } catch { return undefined; }
  }

  _photoAppName(key, policy) {
    if (key === 'other') return 'an app that is not in the user\'s list';
    return policy?.real?.[key]?.name || '';
  }

  _summarise(result, mode) {
    if (this.blocked) return;
    if (this.turn.failed) { result.ok = false; result.summary = this.turn.failed; return; }
    if (this.turn.done != null) {
      result.summary = this.turn.done;
      if (this.turn.declined) result.ok = false;
      return;
    }
    if (this.turn.ran === 0 && this.turn.refused > 0) {
      result.ok = false;
      result.summary = this.turn.lastRefusal ? `blocked: ${this.turn.lastRefusal}` : 'nothing could run';
      return;
    }
    result.summary = mode === 'dry-run' ? 'dry run: nothing was changed' : 'done';
  }

  _end(result) {
    if (this.blocked) return this._blockedResult(result);
    this._state(result.ok ? 'done' : 'paused', result.ok ? '' : 'Stopped');
    this.ui.done?.(result);
    return result;
  }

  _blockedResult(result) {
    result.ok = false;
    result.blocked = { app: this.blocked.app, cap: this.blocked.cap, code: this.blocked.code, reason: this.blocked.reason };
    result.summary = `blocked: ${this.blocked.reason}`;
    result.turns = this.stats.turns;
    result.commands = this.stats.commands;
    this._state('paused', 'Blocked');
    this.ui.blocked?.(result.blocked, result);
    this.ui.done?.(result);
    return result;
  }

  _block(decision) {
    this.blocked = { app: decision.app || '', cap: decision.cap || (decision.code === 'perm:app' ? 'app' : ''), code: decision.code, reason: decision.reason };
    this.turn.done = `blocked: ${decision.reason}`;
  }

  /** more: another parsed command from the same batch is already waiting, so the post-command pause is skipped. */
  async _handle(cmd, { more = false } = {}) {
    this._check();
    if (this.paused) await this._whenResumed();
    if (this._discard) return; // the user touched the screen: what is left of this turn is dropped
    this.turn.count++;
    this.stats.commands++;
    const isPhone = this.kind === 'phone';
    const mutating = !cmd.error && MUTATING.has(cmd.verb);
    const target = mutating && isPhone ? (this.surface.resolve?.(cmd) ?? null) : null;
    const frontApp = isPhone ? (this.surface.currentApp?.() ?? '') : (this.surface.currentApp?.() ?? '');
    const parts = cmd.error ? [{ name: displayText(cmd.raw).slice(0, 120) }] : describeParts(cmd, target);
    const desc = parts.map((p) => p.text ?? p.name).join('');
    const loc = cmd.error ? null : describeI18n(cmd, target);
    const step = (o) => this.ui.step?.({ desc, parts, loc, ...o });
    if (cmd.error) {
      step({ status: 'error', detail: cmd.error });
      this.turn.results.push(`${cmd.raw}: not run (${cmd.error})`);
      return;
    }
    const ctxFor = (t) => ({
      mode: this.mode,
      policy: this._policy(),
      app: this.surface.currentApp?.() ?? frontApp,
      target: t,
      focused: this.surface.focused?.() ?? null,
      surface: this.kind,
    });
    const decision = gate(cmd, ctxFor(target));
    const point = targetPoint(cmd);
    const entry = (outcome, extra = {}) => this._record({ app: decision.app || frontApp, verb: cmd.verb, risk: decision.risk || '', outcome, confirmed: false, code: decision.code || '', desc: auditDescribe(cmd, target), ...extra });

    if (decision.action === 'refuse') {
      step({ status: 'refused', detail: decision.reason, decision });
      this.turn.results.push(`${cmd.raw}: refused (${decision.reason})`);
      this.turn.refused++;
      this.turn.lastRefusal = decision.reason;
      if (MUTATING.has(cmd.verb)) entry('refused');
      if (/^perm:/.test(decision.code || '')) this._block(decision); // D5: a permission refusal ends the run
      return;
    }
    if (decision.action === 'simulate') {
      this._state('working', 'Dry run');
      if (point) { await this.overlay?.moveTo(point.x, point.y, 'would tap', this.fly); this.overlay?.pulse?.(); }
      step({ status: 'planned', detail: decision.reason, decision });
      this.turn.results.push(`${cmd.raw}: planned only (dry run)`);
      this.turn.ran++;
      entry('planned');
      if (!more) await this._sleep(this.pace);
      return;
    }
    let confirmed = false;
    let approvedSig = '';
    if (decision.action === 'confirm') {
      const focusBefore = this.surface.focused?.() ?? null;
      if (point) await this.overlay?.moveTo(point.x, point.y, undefined, this.fly);
      this._state('paused', 'Waiting for you');
      if (this.confirms >= MAX_CONFIRMS_PER_RUN) {
        const why = `Updraft already asked you ${MAX_CONFIRMS_PER_RUN} times in this task, so it stopped. Start a new task to continue.`;
        step({ status: 'refused', detail: why });
        this.turn.results.push(`${cmd.raw}: refused (${why})`);
        this.turn.refused++;
        entry('refused', { code: 'limit:confirm' });
        this._block({ app: decision.app, cap: '', code: 'limit:confirm', reason: why });
        return;
      }
      this.confirms++;
      // The pill shows what is live under the command (the target, or the focused field), never the model's words.
      const pillTarget = target && target.preview ? target : (this.surface.focused?.() ?? target);
      // Both what is typed now and the draft it lands on: `type "\n"` sends a draft written earlier.
      const pending = [cmd.verb === 'type' ? String(cmd.args.text ?? '') : '', String(pillTarget?.draft ?? '')];
      const modelWritten = pending.some((t) => !!t.trim() && !containedIn(t, this.task));
      const ok = await new Promise((resolve, reject) => {
        this._rejectConfirm = () => reject(new Stopped());
        this._cancelConfirm = () => resolve(PAUSED);
        Promise.resolve(this.ui.confirm ? this.ui.confirm(cmd, decision, pillTarget, { modelWritten }) : false).then(resolve, reject);
      }).finally(() => { this._rejectConfirm = null; this._cancelConfirm = null; });
      this._check();
      if (ok === PAUSED) {
        const why = 'the user touched the screen';
        step({ status: 'refused', detail: why, detailKey: 'ui.step.touched' });
        this.turn.results.push(`${cmd.raw}: not run (${why})`);
        entry('refused', { code: 'paused' });
        return;
      }
      if (!ok) {
        step({ status: 'cancelled', detail: 'you said no', detailKey: 'ui.step.declined' });
        this.turn.results.push(`${cmd.raw}: the user declined`);
        this.ui.say?.('Okay, I did not do that.', { key: 'ui.okay' });
        this.turn.done = 'cancelled: you declined a step';
        this.turn.declined = true;
        entry('declined');
        return;
      }
      // The screen and the permissions may have changed while the pill was up.
      const target2 = isPhone ? (this.surface.resolve?.(cmd) ?? null) : null;
      const focusAfter = this.surface.focused?.() ?? null;
      const decision2 = gate(cmd, ctxFor(target2));
      if (decision2.action === 'refuse' && /^perm:/.test(decision2.code || '')) {
        step({ status: 'refused', detail: decision2.reason });
        this.turn.results.push(`${cmd.raw}: refused (${decision2.reason})`);
        this.turn.refused++;
        entry('refused', { code: decision2.code });
        this._block(decision2);
        return;
      }
      const same = signature(target2 || focusAfter) === signature(target || focusBefore);
      if (!same || (decision2.action !== 'confirm' && decision2.action !== 'run')) {
        const why = 'the screen changed while you were deciding';
        step({ status: 'refused', detail: why });
        this.turn.results.push(`${cmd.raw}: not run (${why})`);
        this.turn.refused++;
        this.turn.lastRefusal = why;
        this.turn.failed = `stopped: ${why}`;
        entry('refused', { code: 'changed' });
        return;
      }
      confirmed = true;
      approvedSig = signature(target2);
    }

    // Run it.
    const v = cmd.verb;
    const a = cmd.args;
    if (v === 'say') {
      this.executed.push(cmd);
      this.ui.say?.(a.text);
      step({ status: 'ok' });
      this.turn.ran++;
      return;
    }
    if (v === 'note') {
      this.notes.push(a.text);
      step({ status: 'ok' });
      this.turn.ran++;
      return;
    }
    if (v === 'done') {
      this.turn.done = a.text || 'done';
      step({ status: 'ok' });
      this.turn.ran++;
      return;
    }
    if (v === 'wait') {
      step({ status: 'ok' });
      this.turn.ran++;
      await this._sleep(Math.min(a.ms, 3000));
      return;
    }
    if (v === 'answer') {
      this.executed.push(cmd);
      this.ui.answer?.(a.text);
      step({ status: 'ok' });
      this.turn.ran++;
      return;
    }
    if (SHOW_VERBS.has(v)) {
      this.executed.push(cmd);
      this._state('working', '');
      const at = this.overlay?.draw(cmd) || point;
      if (at) await this.overlay?.moveTo(at.x, at.y, a.label || '', this.fly);
      step({ status: 'ok' });
      this.turn.ran++;
      if (!more) await this._sleep(this.pace);
      return;
    }
    if (MUTATING.has(v)) {
      this._state('working', '');
      if (point) {
        await this.overlay?.moveTo(point.x, point.y, '', this.fly);
        this.overlay?.pulse?.();
      }
      // A touch during the flight pauses before the command lands, not after.
      if (this.paused) await this._whenResumed();
      if (this._discard) return; // also when the user paused and resumed during the flight
      // The cursor animation above takes time, and so does a toast covering a
      // button: judge again what is under the command now, right before it
      // runs. From here to execute() nothing awaits.
      if (isPhone) {
        const targetNow = this.surface.resolve?.(cmd) ?? null;
        const decisionNow = gate(cmd, ctxFor(targetNow));
        if (decisionNow.action === 'refuse' && /^perm:/.test(decisionNow.code || '')) {
          step({ status: 'refused', detail: decisionNow.reason });
          this.turn.results.push(`${cmd.raw}: refused (${decisionNow.reason})`);
          this.turn.refused++;
          entry('refused', { code: decisionNow.code });
          this._block(decisionNow);
          return;
        }
        const approved = decisionNow.action === 'run' || (confirmed && decisionNow.action === 'confirm' && signature(targetNow) === approvedSig);
        if (!approved) {
          const why = 'the screen changed before this step could run';
          step({ status: 'refused', detail: why });
          this.turn.results.push(`${cmd.raw}: not run (${why})`);
          this.turn.refused++;
          this.turn.lastRefusal = why;
          this.turn.failed = `stopped: ${why}`;
          entry('refused', { code: 'changed' });
          return;
        }
      }
      const P = this._policy();
      const F = this.surface.currentApp?.() ?? frontApp;
      const reveal = F === 'home' || can(P, F, 'read');
      const r = this.surface.execute(cmd, { reveal, canEnter: (id) => appEnabled(this._policy(), id) }) || { ok: true, text: '' };
      this.turn.acted++;
      this.turn.ran++;
      step({ status: r.ok ? 'ok' : 'error', detail: r.text });
      this.turn.results.push(`${cmd.raw}: ${r.ok ? 'ok' : 'failed'}${r.text ? ` (${r.text})` : ''}`);
      entry(r.ok ? 'ran' : 'failed', { confirmed });
      // Backstop: the front app must be the home screen or a permitted app.
      if (isPhone) {
        const cur = this.surface.currentApp?.() ?? '';
        if (cur && cur !== 'home' && !appEnabled(this._policy(), cur)) {
          this.surface.home?.();
          this._record({ app: cur, verb: v, outcome: 'contained', code: 'perm:app', desc: `Contained: ${appName(cur)} was entered without permission` });
          this._block({ app: cur, cap: 'app', code: 'perm:app', reason: `${appName(cur)} is not permitted. Turn it on in Apps & permissions.` });
          return;
        }
      }
      if (!more) await this._sleep(this.pace);
      return;
    }
    step({ status: 'ok' });
  }
}
