// The 12 English cases of docs/REALTIME-VOICE-SPEC.md 11.3 (and the twins for earlyOpen). Every expected time below was worked out from
// the rules of sections 4 and 5 (not read off the reference): partials every 250 ms from t = 300, ticks every 50 ms from t = 0, so a
// 150 ms hold ends on a tick exactly; a run of `scroll` takes 250 ms, `back` 300 ms, `open` 900 ms (world.json).
import { mk, partials, fin, K, TL, NU, CTL, REV, DROP, SD, SU, BACK, HOME } from './util.mjs';

const w = (s) => s.split(' ');
const T = (chunks, finalAt, finalText) => [...partials(chunks, 300, 250), fin(finalAt, finalText ?? chunks.join(' '))];

export default [
  // 1 parity: a single tier A-now clause runs the moment it is complete (today's early rule)
  mk({ id: 'en-parity-scroll', inputs: T(w('scroll down'), 800), expect: [K(550, 1, 'scroll down', 'scroll', SD)],
    note: '"scroll" alone is not a command; "scroll down" is, A-now, tail-open: commit at the result that completes it.' }),
  // 2 parity: a single `open` runs at the final only, whatever earlyOpen says (tier B needs a closing boundary)
  mk({ id: 'en-parity-open', inputs: T(w('open mail'), 800), expect: [K(800, 1, 'open mail', 'open', 'open "mail"', 'final')] }),
  mk({ id: 'en-parity-open-off', config: { earlyOpen: false }, inputs: T(w('open mail'), 800), expect: [K(800, 1, 'open mail', 'open', 'open "mail"', 'final')] }),
  // 3 two local clauses with the strong connective, tier A first: the first runs before the final
  mk({ id: 'en-two-strong', inputs: T(w('scroll down then go back'), 1550),
    expect: [K(550, 1, 'scroll down', 'scroll', SD), K(1450, 2, 'go back', 'back', BACK)],
    note: '"go back" is A-hold: it first appears at 1300 and commits 150 ms later, on a tick; clause 1 finished at 800.' }),
  // 3 with `open` first, once per earlyOpen value
  mk({ id: 'en-open-first-early', inputs: T(w('open mail then scroll down'), 1550),
    expect: [K(800, 1, 'open mail', 'open', 'open "mail"'), K(1700, 2, 'scroll down', 'scroll', SD, 'final')],
    note: '"open mail" is closed by "then" at 800, was seen at 550, 800 (seen 2) for 250 ms: tier B commits at 800. Its run ends at 1700; "scroll down" waited behind it and runs as the first remaining clause of the final.' }),
  mk({ id: 'en-open-first-late', config: { earlyOpen: false }, inputs: T(w('open mail then scroll down'), 1550),
    expect: [K(1550, 1, 'open mail', 'open', 'open "mail"', 'final'), K(2450, 2, 'scroll down', 'scroll', SD, 'final')],
    note: 'earlyOpen off: `open` is a barrier, so nothing runs before the final, not even the scroll behind it.' }),
  // 4 the weak connective stays pending until the right side starts like a command
  mk({ id: 'en-weak-pending', inputs: T(w('open mail and scroll down'), 1550),
    expect: [K(1050, 1, 'open mail', 'open', 'open "mail"'), K(1950, 2, 'scroll down', 'scroll', SD, 'final')],
    note: '"and" at 800 has nothing to its right: pending, the clause stays tail-open. At 1050 "scroll" starts like a command: closed, seen 3 times over 500 ms, commit.' }),
  // 5 three parts with a tail: full and play
  mk({ id: 'en-three-tail-full', inputs: T(w('scroll down then go back then turn on wifi'), 2550),
    expect: [K(550, 1, 'scroll down', 'scroll', SD), K(1450, 2, 'go back', 'back', BACK), TL(2550, 'scroll down then go back then turn on wifi', [SD, BACK])] }),
  mk({ id: 'en-three-tail-play', flavor: 'play', inputs: T(w('scroll down then go back then turn on wifi'), 2550),
    expect: [K(550, 1, 'scroll down', 'scroll', SD), K(1450, 2, 'go back', 'back', BACK), NU(2550, 'turn on wifi', [SD, BACK])] }),
  // 6 the recogniser revises a clause before it committed: it runs once, in its final form
  mk({ id: 'en-revise-before', inputs: [{ t: 300, k: 'partial', text: 'back' }, { t: 400, k: 'partial', text: 'home' }, fin(650, 'home')],
    expect: [K(550, 1, 'home', 'home', HOME)], note: '"back" would have committed at 450; "home" replaced it at 400 and commits 150 ms after it first appeared.' }),
  // 7 the recogniser revises a clause after it ran: revisedAfterRun, no second run of the old one, the rest by the final
  mk({ id: 'en-revise-after', inputs: [{ t: 300, k: 'partial', text: 'scroll' }, { t: 550, k: 'partial', text: 'scroll down' }, { t: 800, k: 'partial', text: 'scroll up' }, fin(1050, 'scroll up')],
    expect: [K(550, 1, 'scroll down', 'scroll', SD), REV(800, 1), K(1050, 2, 'scroll up', 'scroll', SU, 'final')] }),
  // 8 retract before and after the commit
  mk({ id: 'en-retract-before', config: { earlyOpen: false }, inputs: T(w('open mail, wait, scroll down'), 1550),
    expect: [K(1300, 3, 'scroll down', 'scroll', SD)],
    note: '"wait" kills the unrun "open mail" (it never runs, not even at the final); the clauses after it are a new queue. The comma is part of the word chunk: "mail," then "wait,".' }),
  mk({ id: 'en-retract-after', inputs: T(w('scroll down, wait, scroll up'), 1550),
    expect: [K(650, 1, 'scroll down', 'scroll', SD), K(1300, 3, 'scroll up', 'scroll', SU)],
    note: 'The comma arrives with "down", so the clause is closed at its first result: tier A-now closed needs seen 2 or 100 ms, hence 650. Nothing is undone: "scroll down" already ran; "scroll up" is the new queue (id 3: the retract is clause 2).' }),
  // 9 stop in last-clause position while a clause runs; the recogniser's late final of the retired recognition is dropped (R10)
  mk({ id: 'en-stop-last-clause', inputs: [{ t: 300, k: 'partial', text: 'scroll' }, { t: 550, k: 'partial', text: 'scroll down' }, { t: 700, k: 'partial', text: 'scroll down, stop' }, fin(950, 'scroll down, stop', { rec: 1 })],
    expect: [K(550, 1, 'scroll down', 'scroll', SD), CTL(700, 'stop'), DROP(950, 'stale')] }),
  // 10 `type` with a connective in the text: one clause, nothing before the final
  mk({ id: 'en-type-connective', inputs: T(w('type hello and then open mail'), 1800),
    expect: [K(1800, 1, 'type hello and then open mail', 'type', 'type "hello and then open mail"', 'final')] }),
  // 11 negation: nothing local
  mk({ id: 'en-negation', inputs: T(w('never scroll down'), 1050), expect: [TL(1050, 'never scroll down', [])] }),
  mk({ id: 'en-negation-second', inputs: T(w('scroll down, never go back'), 1550),
    expect: [K(650, 1, 'scroll down', 'scroll', SD), TL(1550, 'scroll down, never go back', [SD])],
    note: 'Only the clause with the negation is held back; what stood before it was a complete command.' }),
  // 4 (rule 4) a weak connective whose right side is not a command word cuts nothing before the final; at the final rule 4 is waived
  mk({ id: 'en-weak-not-command', inputs: T(w('open mail and maps'), 1300),
    expect: [K(1300, 1, 'open mail', 'open', 'open "mail"', 'final'), TL(2200, 'open mail and maps', ['open "mail"'])],
    note: '"maps" does not start like a command, so "and" is not a boundary in any partial (without rule 4 "open mail" would commit at 1050). At the final rule 1 is enough: the open runs, the rest goes to the model with the line already run.' }),
  // 12 the language trap: a noun list joined by the weak connective is one piece
  mk({ id: 'en-noun-list', inputs: T(w('search for cats and dogs'), 1550), expect: [TL(1550, 'search for cats and dogs', [])] }),
];
