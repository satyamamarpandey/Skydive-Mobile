// The planner loop (Freefall's brain/loop.py, for one screen in a browser).
//
// Each turn: read the screen (element table, or the shared screenshot), send
// it with the task, stream the reply, and run every command line the moment
// its newline arrives, through the safety gate and the current mode. Fresh
// screen next turn, until `done`, a stop, or the turn limit.

import { LineParser, MUTATING, SHOW_VERBS, targetPoint } from './commands.js';
import { gate, describe } from './safety.js';
import { systemPrompt, turnMessage } from './prompt.js';
import { InstantMatcher } from './instant.js';
import { demoPlan, demoStream } from './demo.js';
import { stream as providerStream } from './providers.js';

export const MAX_TURNS = 8;
export const MAX_COMMANDS_PER_TURN = 14;

class Stopped extends Error {
  constructor() {
    super('stopped');
    this.name = 'Stopped';
  }
}

export class Agent {
  /**
   * surface: {snapshot(), execute(cmd), elementAt(x, y), focused(), image()}
   * overlay: {moveTo, setState, setLabel, draw, pulse, clear, setSize} (optional)
   * ui: {state, step, say, answer, done, error, confirm(cmd, reason) -> Promise<bool>}
   * config(): {provider, model, key, baseUrl, language}
   */
  constructor({ surface, overlay, ui = {}, config, streamImpl, pace = 260 }) {
    this.surface = surface;
    this.overlay = overlay;
    this.ui = ui;
    this.config = config;
    this.streamImpl = streamImpl || providerStream;
    this.pace = pace;
    this.instant = new InstantMatcher();
    this.running = false;
  }

  setSurface(surface) {
    this.surface = surface;
  }

  stop() {
    if (!this.running) return;
    this.stopped = true;
    this.abort?.abort();
    this._rejectConfirm?.();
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

  /** Runs one request. Resolves to a summary {ok, summary, turns, commands, instant}. */
  async run(task, { mode = 'drive' } = {}) {
    if (this.running) throw new Error('A task is already running');
    this.running = true;
    this.stopped = false;
    this.abort = new AbortController();
    this.mode = mode;
    this.notes = [];
    this.stats = { turns: 0, commands: 0, firstTokenMs: [], started: performance.now() };
    const result = { ok: true, summary: '', turns: 0, commands: 0, instant: false };
    try {
      const screen0 = this.surface.snapshot();
      const instant = screen0.kind === 'phone' && mode !== 'guide' ? this.instant.match(task, screen0) : null;
      if (instant) {
        result.instant = true;
        this._state('working', '');
        const parser = new LineParser({ elements: screen0.elements, bounds: screen0 });
        this.turn = { results: [], acted: 0, done: null };
        for (const c of [...parser.feed(instant), ...parser.flush()]) await this._handle(c);
        result.summary = this.turn.done ?? (mode === 'dry-run' ? 'dry run: nothing was changed' : 'done');
        result.commands = this.stats.commands;
        this._finish(result);
        return result;
      }

      const cfg = this.config();
      const history = [];
      let results = [];
      for (let turn = 0; turn < MAX_TURNS; turn++) {
        this._check();
        const screen = this.surface.snapshot();
        this.overlay?.clear?.();
        this._state('thinking', '');
        history.push({ role: 'user', content: turnMessage({ task, screen, turn, results, notes: this.notes, language: cfg.language }) });
        const parser = new LineParser({ elements: screen.elements || null, bounds: screen });
        this.turn = { results: [], acted: 0, done: null, count: 0, refusedInGuide: 0 };
        let reply = '';
        const t0 = performance.now();
        let first = true;
        const chunks = cfg.provider === 'demo'
          ? demoStream(demoPlan({ task, screen, turn, mode }), { signal: this.abort.signal, delayMs: this.pace ? 12 : 0 })
          : this.streamImpl(
            { provider: cfg.provider, model: cfg.model, key: cfg.key, baseUrl: cfg.baseUrl },
            {
              system: systemPrompt(mode),
              messages: history,
              image: screen.kind === 'photo' ? this.surface.image() : null,
              signal: this.abort.signal,
              maxTokens: mode === 'guide' ? 1200 : 700,
            },
          );
        for await (const chunk of chunks) {
          this._check();
          if (first) { this.stats.firstTokenMs.push(Math.round(performance.now() - t0)); first = false; }
          reply += chunk;
          for (const c of parser.feed(chunk)) {
            if (this.turn.count >= MAX_COMMANDS_PER_TURN) break;
            await this._handle(c);
            if (this.turn.done != null) break;
          }
          if (this.turn.done != null || this.turn.count >= MAX_COMMANDS_PER_TURN) break;
        }
        if (this.turn.done == null) for (const c of parser.flush()) await this._handle(c);
        this.stats.turns++;
        history.push({ role: 'assistant', content: reply.trim() || '(no commands)' });
        results = this.turn.results;

        if (this.turn.done != null) { result.summary = this.turn.done; break; }
        if (this.turn.count === 0) {
          // Prose only: show it rather than looping on it.
          const prose = parser.prose.join(' ').slice(0, 600);
          if (prose) this.ui.say?.(prose);
          result.summary = prose ? 'answered' : 'the model wrote no commands';
          result.ok = !!prose;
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
      this._finish(result);
      return result;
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

  _finish(result) {
    this._state('done', '');
    this.ui.done?.(result);
  }

  async _handle(cmd) {
    this._check();
    this.turn.count++;
    this.stats.commands++;
    const desc = cmd.error ? cmd.raw : describe(cmd);
    if (cmd.error) {
      this.ui.step?.({ desc, status: 'error', detail: cmd.error });
      this.turn.results.push(`${cmd.raw}: not run (${cmd.error})`);
      return;
    }
    const decision = gate(cmd, {
      mode: this.mode,
      elementAt: (x, y) => this.surface.elementAt?.(x, y),
      focused: this.surface.focused?.(),
    });
    const point = targetPoint(cmd);

    if (decision.action === 'refuse') {
      this.ui.step?.({ desc, status: 'refused', detail: decision.reason });
      this.turn.results.push(`${cmd.raw}: refused (${decision.reason})`);
      return;
    }
    if (decision.action === 'simulate') {
      this._state('working', 'Dry run');
      if (point) { await this.overlay?.moveTo(point.x, point.y, 'would tap'); this.overlay?.pulse?.(); }
      this.ui.step?.({ desc, status: 'planned', detail: decision.reason });
      this.turn.results.push(`${cmd.raw}: planned only (dry run)`);
      await this._sleep(this.pace);
      return;
    }
    if (decision.action === 'confirm') {
      if (point) await this.overlay?.moveTo(point.x, point.y);
      this._state('paused', 'Waiting for you');
      const ok = await new Promise((resolve, reject) => {
        this._rejectConfirm = () => reject(new Stopped());
        Promise.resolve(this.ui.confirm ? this.ui.confirm(cmd, decision.reason) : false).then(resolve, reject);
      }).finally(() => { this._rejectConfirm = null; });
      this._check();
      if (!ok) {
        this.ui.step?.({ desc, status: 'cancelled', detail: 'you said no' });
        this.turn.results.push(`${cmd.raw}: the user declined`);
        this.ui.say?.('Okay, I did not do that.');
        this.turn.done = 'cancelled: you declined a step';
        return;
      }
    }

    // Run it.
    const v = cmd.verb;
    const a = cmd.args;
    if (v === 'say') {
      this.ui.say?.(a.text);
      this.ui.step?.({ desc, status: 'ok' });
      return;
    }
    if (v === 'note') {
      this.notes.push(a.text);
      this.ui.step?.({ desc, status: 'ok' });
      return;
    }
    if (v === 'done') {
      this.turn.done = a.text || 'done';
      this.ui.step?.({ desc, status: 'ok' });
      return;
    }
    if (v === 'wait') {
      this.ui.step?.({ desc, status: 'ok' });
      await this._sleep(Math.min(a.ms, 3000));
      return;
    }
    if (v === 'answer') {
      this.ui.answer?.(a.text);
      this.ui.step?.({ desc, status: 'ok' });
      return;
    }
    if (SHOW_VERBS.has(v)) {
      this._state('working', '');
      const at = this.overlay?.draw(cmd) || point;
      if (at) await this.overlay?.moveTo(at.x, at.y, a.label || '');
      this.ui.step?.({ desc, status: 'ok' });
      await this._sleep(this.pace);
      return;
    }
    if (MUTATING.has(v)) {
      this._state('working', '');
      if (point) {
        await this.overlay?.moveTo(point.x, point.y, '');
        this.overlay?.pulse?.();
      }
      const r = this.surface.execute(cmd) || { ok: true, text: '' };
      this.turn.acted++;
      this.ui.step?.({ desc, status: r.ok ? 'ok' : 'error', detail: r.text });
      this.turn.results.push(`${cmd.raw}: ${r.ok ? 'ok' : 'failed'}${r.text ? ` (${r.text})` : ''}`);
      await this._sleep(this.pace);
      return;
    }
    this.ui.step?.({ desc, status: 'ok' });
  }
}
