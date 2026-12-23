// core.json: the language-neutral rules (taint, stop and cancel in every state, order, the ledger, the caps, R10 to R13), English text.
// Not built, so no case: speculation (owner decision 2). Every expectation was worked out by hand from the rules cited in `note`.
import { mk, partials, fin, K, TL, NU, CTL, CAN, DROP, DEF, REV, SD, SU, PGD, BACK } from './util.mjs';

const w = (s) => s.split(' ');
const P = (t, text, extra = {}) => ({ t, k: 'partial', text, ...extra });
const T = (chunks, finalAt, extra) => [...partials(chunks, 300, 250), fin(finalAt, chunks.join(' '), extra)];
const TURN = [P(300, 'turn'), P(550, 'turn on'), P(800, 'turn on wifi'), fin(1050, 'turn on wifi')]; // a tail, then THINKING (the model never answers)
const OPEN_OFF = { earlyOpen: false };
const pleases = (n) => Array(n).fill('please');

export default [
  // ---- taint (R4): before an utterance, between clauses, after a commit, a late final; stop and cancel still honoured
  mk({ id: 'core-taint-before', inputs: [{ t: 100, k: 'speaking', on: true }, P(300, 'scroll'), P(550, 'scroll down'), fin(800, 'scroll down')],
    expect: [DROP(300, 'tainted'), DROP(550, 'tainted'), DROP(800, 'tainted')], note: 'Updraft spoke during this recognition: every partial and the final are dropped. R4.' }),
  mk({ id: 'core-taint-after-commit', inputs: [P(300, 'scroll'), P(550, 'scroll down'), { t: 700, k: 'speaking', on: true }, P(800, 'scroll down then open mail'), { t: 900, k: 'speaking', on: false }, fin(1050, 'scroll down then open mail')],
    expect: [K(550, 1, 'scroll down', 'scroll', SD), DROP(800, 'tainted'), DROP(1050, 'tainted')], note: 'The scroll ran before the speech; nothing of the rest runs.' }),
  mk({ id: 'core-taint-queued', config: OPEN_OFF, inputs: [P(300, 'open'), P(550, 'open mail then'), P(800, 'open mail then scroll'), { t: 900, k: 'speaking', on: true }, P(1050, 'open mail then scroll down'), fin(1300, 'open mail then scroll down')],
    expect: [CAN(900, [1, 2], 'tainted'), DROP(1050, 'tainted'), DROP(1300, 'tainted')], note: 'Clauses that were waiting are cancelled (ids are positions + 1) when the speech starts.' }),
  mk({ id: 'core-taint-late-final', inputs: [{ t: 100, k: 'speaking', on: true }, { t: 500, k: 'speaking', on: false }, fin(900, 'scroll down')],
    expect: [DROP(900, 'tainted')], note: 'A final that arrives after the speech ended still belongs to a recognition that overlapped it.' }),
  mk({ id: 'core-taint-stop-honoured', inputs: [{ t: 100, k: 'speaking', on: true }, P(300, 'stop')], expect: [CTL(300, 'stop')] }),
  mk({ id: 'core-taint-cancel-honoured', inputs: [{ t: 100, k: 'speaking', on: true }, P(300, 'cancel'), fin(600, 'cancel')], expect: [CTL(300, 'cancel')] }),
  mk({ id: 'core-taint-no-last-clause-form', inputs: [{ t: 100, k: 'speaking', on: true }, P(300, 'scroll down, stop')], expect: [DROP(300, 'tainted')],
    note: '7.1: the last-clause form is not applied while tainted (Updraft\'s own sentence may end in such a word); only the whole-text form is.' }),
  // ---- stop and cancel in every state of section 8 (R5)
  mk({ id: 'core-stop-listening', inputs: [P(300, 'stop'), fin(500, 'stop', { rec: 1 })], expect: [CTL(300, 'stop'), DROP(500, 'stale')], note: 'The recogniser\'s own final of the retired recognition is dropped (R10).' }),
  mk({ id: 'core-stop-hearing', inputs: [P(300, 'open'), P(550, 'open mail,'), P(800, 'open mail, stop'), fin(1000, 'open mail, stop', { rec: 1 })],
    expect: [CTL(800, 'stop'), CAN(800, [1], 'stop'), DROP(1000, 'stale')], note: 'Stop is evaluated before the commit of the same event: "open mail" (closed at 550, seen at 550 and 800) never runs.' }),
  mk({ id: 'core-stop-acting', inputs: [...partials(w('open mail and scroll down'), 300, 250), P(1450, 'open mail and scroll down, stop'), fin(1700, 'open mail and scroll down, stop', { rec: 1 })],
    expect: [K(1050, 1, 'open mail', 'open', 'open "mail"'), CTL(1450, 'stop'), CAN(1450, [2], 'stop'), DROP(1700, 'stale')], note: 'The open that is running finishes (one action is atomic); the queued scroll does not run.' }),
  mk({ id: 'core-stop-thinking', inputs: [...TURN, P(1500, 'stop')], expect: [TL(1050, 'turn on wifi'), CTL(1500, 'stop')] }),
  mk({ id: 'core-stop-speaking', inputs: [...TURN, { t: 1300, k: 'speaking', on: true }, P(1500, 'stop')], expect: [TL(1050, 'turn on wifi'), CTL(1500, 'stop')] }),
  mk({ id: 'core-stop-confirm', inputs: [...TURN, { t: 1300, k: 'hold', on: true, why: 'confirm' }, P(1500, 'stop')], expect: [TL(1050, 'turn on wifi'), CTL(1500, 'stop')] }),
  mk({ id: 'core-cancel-hearing', config: OPEN_OFF, inputs: [P(300, 'open'), P(550, 'open mail,'), P(800, 'open mail, cancel'), fin(1050, 'open mail, cancel')],
    expect: [CTL(800, 'cancel'), CAN(800, [1], 'cancel')], note: 'Cancel clears what stood before it; nothing runs at the final.' }),
  mk({ id: 'core-cancel-thinking', inputs: [...TURN, P(1500, 'cancel')], expect: [TL(1050, 'turn on wifi'), CTL(1500, 'cancel')] }),
  // ---- the verdict of a streamed clause: confirm and refuse defer it (no pill before the final), a failure cancels the rest
  mk({ id: 'core-deferred-confirm', world: { verdicts: { 1: 'confirm' } }, inputs: [P(300, 'go'), P(550, 'go back'), fin(800, 'go back')],
    expect: [K(700, 1, 'go back', 'back', BACK), DEF(700, 1), K(800, 1, 'go back', 'back', BACK, 'final')], note: '5.2 condition 5: the gate said confirm: nothing happens now, the clause is judged again at the final.' }),
  mk({ id: 'core-deferred-refuse', world: { verdicts: { 1: 'refuse' } }, inputs: [P(300, 'go'), P(550, 'go back'), fin(800, 'go back')],
    expect: [K(700, 1, 'go back', 'back', BACK), DEF(700, 1), K(800, 1, 'go back', 'back', BACK, 'final')] }),
  mk({ id: 'core-failing-clause', world: { verdicts: { 1: 'fail' }, durations: { scroll: 1800 } }, inputs: T(w('scroll down then go back then turn on wifi'), 2550),
    expect: [K(550, 1, 'scroll down', 'scroll', SD), CAN(2350, [2, 3], 'failed')], note: '6.1: the first clause fails at 2350: the rest (clause 2 and the tail) is cancelled and nothing is started at the final.' }),
  mk({ id: 'core-order-slow-runs', world: { durations: { scroll: 600 } }, inputs: [...partials(w('scroll down then go back'), 300, 100), fin(1000, 'scroll down then go back')],
    expect: [K(400, 1, 'scroll down', 'scroll', SD), K(1000, 2, 'go back', 'back', BACK)], note: '"go back" would be ready at 850; it waits for the scroll that ends at 1000.' }),
  // ---- the limits
  (() => {
    const c = w('scroll up then scroll down then scroll up then scroll down then scroll up then scroll down then scroll up');
    return mk({ id: 'core-max-clauses', inputs: [...partials(c, 300, 100), fin(2400, c.join(' '))],
      expect: [K(400, 1, 'scroll up', 'scroll', SU), K(700, 2, 'scroll down', 'scroll', SD), K(1000, 3, 'scroll up', 'scroll', SU), K(1300, 4, 'scroll down', 'scroll', SD), K(1600, 5, 'scroll up', 'scroll', SU),
        K(1900, 6, 'scroll down', 'scroll', SD), REV(2000, 6), TL(2400, c.join(' '), [SU, SD, SU, SD, SU, SD])],
      note: 'MAX_CLAUSES 6: the sixth clause takes the rest of the text. "scroll down" ran at 1900; "then scroll up" joins it at 2000 and the clause is no longer the one that ran: revisedAfterRun, no second run, the rest is the tail.' });
  })(),
  mk({ id: 'core-length-limit', config: OPEN_OFF, inputs: [...partials([...pleases(43), ...w('open mail then go back')], 300, 100), fin(5200, [...pleases(43), ...w('open mail then go back')].join(' '))],
    expect: [TL(5200, [...pleases(43), ...w('open mail then go back')].join(' '))], note: 'MAX_UTTERANCE_CHARS 300: "then" starts at offset 313, past the limit, so it cuts nothing: one clause that is not a command.' }),
  mk({ id: 'core-length-limit-short', config: OPEN_OFF, inputs: [...partials([...pleases(30), ...w('open mail then go back')], 300, 100), fin(3900, [...pleases(30), ...w('open mail then go back')].join(' '))],
    expect: [K(3900, 1, [...pleases(30), 'open', 'mail'].join(' '), 'open', 'open "mail"', 'final'), K(4800, 2, 'go back', 'back', BACK, 'final')], note: 'The same sentence with 30 polite words ("then" at offset 220): cut as usual.' }),
  // ---- undo (7.4): inside and outside the window, after an app change, of an `open`
  mk({ id: 'core-undo-in-window', inputs: [P(300, 'scroll'), P(550, 'scroll down'), fin(800, 'scroll down'), P(1200, 'undo'), fin(1450, 'undo')],
    expect: [K(550, 1, 'scroll down', 'scroll', SD), K(1200, 1, 'undo', 'undo', SU)], note: 'The inverse is the opposite scroll, tier A-now; the driver passes the person\'s own word "undo" through the door (R11).' }),
  mk({ id: 'core-undo-outside-window', inputs: [P(300, 'scroll'), P(550, 'scroll down'), fin(800, 'scroll down'), P(17000, 'undo'), fin(17250, 'undo')],
    expect: [K(550, 1, 'scroll down', 'scroll', SD), TL(17250, 'undo')], note: '16.45 s after the scroll: more than UNDO_WINDOW_MS, so it is not local (a tail in full).' }),
  mk({ id: 'core-undo-app-changed', inputs: [{ t: 100, k: 'screen', app: 'Settings' }, P(300, 'scroll'), P(550, 'scroll down'), fin(800, 'scroll down'), { t: 1000, k: 'screen', app: 'Mail' }, P(1200, 'undo'), fin(1450, 'undo')],
    expect: [K(550, 1, 'scroll down', 'scroll', SD), TL(1450, 'undo')] }),
  mk({ id: 'core-undo-of-open', inputs: [P(300, 'open'), P(550, 'open mail'), fin(800, 'open mail'), P(2000, 'undo'), fin(2250, 'undo')],
    expect: [K(800, 1, 'open mail', 'open', 'open "mail"', 'final'), K(2250, 1, 'undo', 'undo', 'undo-none', 'final')], note: '"I can\'t undo that. Say back or home.": a local answer, never early.' }),
  // ---- the amount tail, a touch, THINKING, the again memory, page and clear
  mk({ id: 'core-amount-tail', inputs: [P(300, 'scroll'), P(550, 'scroll down'), P(800, 'scroll down a'), P(1050, 'scroll down a lot'), fin(1300, 'scroll down a lot')],
    expect: [K(550, 1, 'scroll down', 'scroll', SD), DROP(1050, 'orphan')], note: '5.3: "a lot" after a committed scroll is dropped; it never becomes a task. "a" is a prefix of an amount word and waits silently.' }),
  mk({ id: 'core-touch', config: OPEN_OFF, inputs: [P(300, 'open'), P(550, 'open mail'), P(800, 'open mail and'), P(1050, 'open mail and scroll'), { t: 1100, k: 'touch' }, P(1300, 'open mail and scroll down'), fin(1550, 'open mail and scroll down')],
    expect: [CAN(1100, [1, 2], 'touch')], note: '7.5: a touch clears the queue; the words said so far never run, also at the final.' }),
  mk({ id: 'core-busy-thinking', inputs: [...TURN, P(1500, 'scroll down'), fin(1800, 'scroll down')], expect: [TL(1050, 'turn on wifi'), DROP(1500, 'busy'), DROP(1800, 'busy')], note: 'An utterance during THINKING is dropped, visibly, not queued.' }),
  mk({ id: 'core-busy-acting', inputs: [P(300, 'open'), P(550, 'open mail'), fin(800, 'open mail'), P(1000, 'scroll down'), fin(1250, 'scroll down')],
    expect: [K(800, 1, 'open mail', 'open', 'open "mail"', 'final'), DROP(1000, 'busy'), DROP(1250, 'busy')] }),
  mk({ id: 'core-again-memory', inputs: [P(300, 'scroll'), P(550, 'scroll down'), P(800, 'scroll down then'), P(1050, 'scroll down then again'), fin(1300, 'scroll down then again')],
    expect: [K(550, 1, 'scroll down', 'scroll', SD), K(1050, 2, 'again', 'again', SD)], note: '"again" repeats the scroll of clause 1 (the matcher\'s own memory, 15 s).' }),
  mk({ id: 'core-page-clear', inputs: T(w('page down then clear'), 1300), expect: [K(550, 1, 'page down', 'page', PGD), K(1050, 2, 'clear', 'clear', 'clear')] }),
  mk({ id: 'core-play-local-only', flavor: 'play', inputs: T(w('scroll down then go back'), 1550), expect: [K(550, 1, 'scroll down', 'scroll', SD), K(1450, 2, 'go back', 'back', BACK)], note: 'V9: play streams local clauses.' }),
  // ---- the web (isFinal prefix) and an engine that reports an unstable suffix (5.2 condition 3)
  mk({ id: 'core-final-prefix-hold', inputs: [P(300, 'go back', { finalPrefix: 'go back' }), fin(500, 'go back')], expect: [K(300, 1, 'go back', 'back', BACK)], note: 'Wholly inside isFinal results: the 150 ms hold is treated as met.' }),
  mk({ id: 'core-final-prefix-open', inputs: [P(300, 'open mail then', { finalPrefix: 'open mail then' }), fin(500, 'open mail then')], expect: [K(300, 1, 'open mail', 'open', 'open "mail"')], note: 'Closed tier B with the web\'s final prefix: seen and age are treated as met.' }),
  mk({ id: 'core-final-prefix-open-off', config: OPEN_OFF, inputs: [P(300, 'open mail then', { finalPrefix: 'open mail then' }), fin(500, 'open mail then')], expect: [K(500, 1, 'open mail', 'open', 'open "mail"', 'final')], note: 'The tier must still be allowed: earlyOpen false means never.' }),
  mk({ id: 'core-unstable-suffix', inputs: [P(300, 'go back', { unstableFrom: 3 }), P(500, 'go back'), fin(600, 'go back')], expect: [K(500, 1, 'go back', 'back', BACK)], note: 'A clause that overlaps the unstable suffix does not commit (not at 450, when the hold would be met).' }),
  // ---- an app whose name contains a connective, the setting off, R10, R12, R11
  mk({ id: 'core-app-name-connective', inputs: T(w('open rock and roll radio'), 1550), expect: [TL(1550, 'open rock and roll radio')], note: 'Rule 3: "rock and roll" is inside a permitted app\'s name, so "and" cuts nothing; without the rule the final would run open "rock" and send "roll radio" to the model.' }),
  mk({ id: 'core-stream-off-single', config: { stream: false }, inputs: [P(300, 'scroll'), P(550, 'scroll down'), fin(800, 'scroll down')], expect: [K(550, 1, 'scroll down', 'scroll', SD)], note: 'A single-clause utterance behaves as today with the setting off (the parity cases are the same trace with it on).' }),
  mk({ id: 'core-stream-off-multi', config: { stream: false }, inputs: T(w('scroll down then go back'), 1550),
    expect: [K(550, 1, 'scroll down', 'scroll', SD), REV(800, 1), TL(1550, 'scroll down then go back', [SD])], note: 'With the setting off the whole text is one clause: the early rule fires on the first complete command, the rest is not cut.' }),
  mk({ id: 'core-stable-then-final', inputs: [P(300, 'scroll'), P(550, 'scroll down'), fin(1000, 'scroll down', { rec: 1 })], expect: [K(550, 1, 'scroll down', 'scroll', SD), DROP(1000, 'stale')],
    note: 'R10: StableText ended the utterance at 900 (550 + 350 ms); the recogniser\'s own final of the retired id at 1000 is dropped, so nothing runs twice.' }),
  mk({ id: 'core-stale-partial', inputs: [P(300, 'scroll'), P(550, 'scroll down'), fin(800, 'scroll down'), P(900, 'scroll down', { rec: 1 }), fin(1000, 'scroll down', { rec: 1 })],
    expect: [K(550, 1, 'scroll down', 'scroll', SD), DROP(900, 'stale'), DROP(1000, 'stale')] }),
  mk({ id: 'core-held-final-dropped', inputs: [P(300, 'scroll'), { t: 400, k: 'hold', on: true, why: 'service' }, P(550, 'scroll down'), fin(800, 'scroll down')], expect: [DROP(800, 'held')], note: 'R12: nothing commits while a run could not start, and the final is dropped.' }),
  mk({ id: 'core-held-released', inputs: [{ t: 100, k: 'hold', on: true, why: 'call' }, P(300, 'scroll'), P(550, 'scroll down'), { t: 600, k: 'hold', on: false }, fin(800, 'scroll down')], expect: [K(600, 1, 'scroll down', 'scroll', SD)] }),
  mk({ id: 'core-refer-no-commit', config: OPEN_OFF, inputs: T(w('open mail, not that one'), 1550), expect: [TL(1550, 'open mail, not that one')],
    note: 'R11, 7.3: "not that one" retracts "open mail" and is a tail; it produces no command by itself (no automatic "show numbers").' }),
  mk({ id: 'core-refer-play', flavor: 'play', config: OPEN_OFF, inputs: T(w('open mail, not that one'), 1550), expect: [NU(1550, 'not that one', [], { refer: true })] }),
  mk({ id: 'core-open-twice', inputs: T(w('open mail then open maps'), 1550), expect: [K(800, 1, 'open mail', 'open', 'open "mail"'), K(1700, 2, 'open maps', 'open', 'open "maps"', 'final')],
    note: 'Tier B needs a closing boundary: the last clause of an utterance never opens before the final.' }),
  mk({ id: 'core-open-sensitive', inputs: T(w('open wallet then scroll down'), 1550), expect: [K(1550, 1, 'open wallet', 'open', 'open "wallet"', 'final'), K(2450, 2, 'scroll down', 'scroll', SD, 'final')], note: 'A sensitive app never opens early.' }),
  mk({ id: 'core-open-not-permitted', inputs: T(w('open messages then scroll down'), 1550), expect: [K(1550, 1, 'open messages', 'open', 'open "messages"', 'final'), K(2450, 2, 'scroll down', 'scroll', SD, 'final')] }),
  mk({ id: 'core-open-unknown', inputs: T(w('open zzz then scroll down'), 1550), expect: [K(1550, 1, 'open zzz', 'open', 'open "zzz"', 'final'), K(2450, 2, 'scroll down', 'scroll', SD, 'final')] }),
  mk({ id: 'core-earlyopen-off-never', config: OPEN_OFF, inputs: T(w('open mail then open maps then go back'), 2050),
    expect: [K(2050, 1, 'open mail', 'open', 'open "mail"', 'final'), K(2950, 2, 'open maps', 'open', 'open "maps"', 'final'), K(3850, 3, 'go back', 'back', BACK, 'final')], note: 'earlyOpen false: no open before the final, and what stands behind an open waits too.' }),
  // ---- device phrases (R13) and numbers: the fake world supplies them
  mk({ id: 'core-device-never-early', inputs: T(w('pause the music then scroll down'), 1800), expect: [K(1800, 1, 'pause the music', 'device', 'device pause', 'final'), K(2100, 2, 'scroll down', 'scroll', SD, 'final')], note: 'A device phrase closes a clause to its left but is never in the allowlist, so it is a barrier.' }),
  mk({ id: 'core-device-slot', inputs: T(w('remind me to buy milk and scroll down'), 2300), expect: [K(2300, 1, 'remind me to buy milk and scroll down', 'device', 'device remind', 'final')], note: 'A phrase with a {text} slot takes everything to the end, like type.' }),
  mk({ id: 'core-numbers-hold', inputs: [P(300, 'show'), P(550, 'show numbers'), fin(800, 'show numbers')], expect: [K(700, 1, 'show numbers', 'numbers', 'numbers on')] }),
  mk({ id: 'core-click-whole-utterance', inputs: [P(300, 'click'), P(550, 'click 12'), fin(800, 'click 12')], expect: [K(700, 1, 'click 12', 'click', 'click 12')], note: 'click N keeps today\'s 150 ms hold as the whole utterance.' }),
  mk({ id: 'core-click-then-more-same-result', inputs: T(w('click 12 then scroll down'), 1550), expect: [K(700, 1, 'click 12', 'click', 'click 12'), K(1300, 2, 'scroll down', 'scroll', SD)], note: 'The text of "click 12" was unchanged for 150 ms before "then" came: today\'s rule fires it, exactly as it does now.' }),
  mk({ id: 'core-click-closed-waits', inputs: [P(300, 'click'), P(550, 'click 12 then'), P(800, 'click 12 then scroll'), P(1050, 'click 12 then scroll down'), fin(1300, 'click 12 then scroll down')],
    expect: [K(1300, 1, 'click 12', 'click', 'click 12', 'final'), K(1600, 2, 'scroll down', 'scroll', SD, 'final')], note: 'Inside a multi-clause utterance (closed at its first result) click N waits for the final.' }),
  // ---- the end of an utterance without the recogniser's final (StableText)
  mk({ id: 'core-stable-end-tail', inputs: [P(300, 'turn'), P(550, 'turn on'), P(800, 'turn on wifi')], expect: [TL(1150, 'turn on wifi')], note: 'No final result: the transcript was unchanged for stableMs (350), the utterance ends at 1150.' }),
  mk({ id: 'core-diverged-multiset', inputs: [...partials(w('scroll down then go back'), 300, 100), P(950, 'scroll up then go back'), fin(1100, 'scroll up then go back')],
    expect: [K(400, 1, 'scroll down', 'scroll', SD), K(850, 2, 'go back', 'back', BACK), REV(950, 1), K(1150, 3, 'scroll up', 'scroll', SU, 'final')], note: '5.3: "go back" matches its ledger entry and is not run again; "scroll up" is what was finally said and was not done.' }),
];
