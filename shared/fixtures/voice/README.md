# Real-time voice fixtures (docs/REALTIME-VOICE-SPEC.md 11)

The cases every implementation of `ClauseStream` must pass: the JS reference (`js/stream.js`, test `tests/unit/stream-fixtures.test.mjs`), the Kotlin
port (A-S1, `StreamFixturesTest`) and the Swift port (I-S1, `StreamFixturesTests`). A case is a trace of recogniser events and the exact events the
layer must answer with. A difference is a bug in the implementation, not in the case, unless the spec is what is wrong.

```
core.json     language-neutral rules (taint, stop and cancel in every state, order, ledger, limits, undo, R10 to R13); English text
<lang>.json   en es hi pt id ar fr bn ru ja zh de tr ur (14 files): the twelve cases of spec 11.3 (and the twins for earlyOpen) in that language
world.json    the fake world all harnesses share
```

All non-ASCII text is written as `\uXXXX`, so no tool can alter it. The fixtures hold scripted phrases only (R8).

## A case

```json
{ "id": "en-open-first-early", "lang": "en", "langs": ["en"], "needs": ["open", "scroll"], "flavor": "full",
  "config": { "stream": true, "earlyOpen": true, "stableMs": 350, "speculate": false },
  "world": { "verdicts": { "1": "confirm" }, "durations": { "scroll": 600 }, "tailMs": 500 },
  "note": "why", "in": [ ... ], "out": [ ... ] }
```

* `needs`: the kinds of command the case depends on (every kind the instant matcher or the fake world classified in any result). A platform that lacks
  one **skips the case and counts it**; the count per platform is pinned so that a silent skip of everything fails.
* `config` is always written out whole. `earlyOpen` is `true` by default in the app (owner decision) and every case names it. `speculate` is always false:
  speculative planning is not built.
* `world` is optional: `verdicts` (clause id to `confirm`, `refuse` or `fail`), `durations` (ms per kind, replacing world.json), `tailMs` (the model's run
  of a tail ends after this many ms; without it a tail never ends and the state stays THINKING).

### Input events (`in`), each `{ t, k, ... }`

| k | fields | meaning |
|---|---|---|
| `listen` | | listening starts (a recognition with id 1) |
| `partial` | `text`, optional `finalPrefix` (the part the web recogniser marked `isFinal`), `unstableFrom` (UTF-16 index where the engine reports an unstable suffix), `rec` | an interim result: the whole transcript so far |
| `final` | `text`, optional `conf`, `rec` | the recogniser's final |
| `hold` | `on`, `why` (`service`, `confirm`, `latch`, `call`) | R12: a run could not start (`confirm` also shows the state CONFIRM) |
| `speaking` | `on` | Updraft speaks (taint, R4) |
| `touch` | | a touch outside Updraft's windows |
| `screen` | `app` | the app in front changed (undo only works in the app it ran in) |
| `stopListening` | | listening ends |

`rec` is the recognition id. It defaults to the current one; a case names it to deliver an event to a recognition that was retired (R10).

### Output events (`out`), each `{ t, e, ... }`

`state` (`s`: OFF LISTENING HEARING ACTING THINKING CONFIRM SPEAKING), `commit` (`id`, `text` the raw clause, `kind`, `line` the command line, `phase`
`partial` or `final`), `deferred` (`id`), `done` (`id`, `ok`; `id` is `"tail"` for the model's run), `cancel` (`ids`, `why`), `revisedAfterRun` (`id`),
`drop` (`why`: `tainted` `orphan` `busy` `stale` `held`), `control` (`c`: `stop` or `cancel`), `final` (`text`, optional `via: "stable"`,
`lowConfidence`), `tail` (`task` = the whole final transcript, `prelude` = the lines already run, at most 6 of at most 120 characters),
`notUnderstood` (`text`, `done`, optional `refer`; the `play` flavor has no tail). Captions and tones are derived from these and are not in the fixtures.

Ids: a commit's `id` is the position of its clause in the utterance plus one; if that id is taken (a diverged utterance runs a clause again at its
final) it is the highest id so far plus one. The ids in a `cancel` are the same numbers for clauses that have not run.

## The harness (identical on every platform)

1. The clock is the trace's. A tick (`{ k: "tick" }`) is delivered every 50 ms from the first event to 1000 ms after the last. At equal times: the
   fake world's answers first, then the inputs in their order, then the tick.
2. The fake world answers by itself. When the layer emits `commit`: after the duration of its kind (`world.json`: scroll 250, page 250, back 300, home
   300, open 900, numbers 50, everything else 300) it feeds back `done` (ok); with a verdict `confirm` or `refuse` on a streamed (`partial`) clause it
   feeds back `deferred` at the same time instead (no confirmation pill before the final; the clause is run again at the final); with `fail` it feeds back
   `done` with ok false. At the final a `refuse` is a `done` with ok false at once and a `confirm` is run normally. When the layer emits `tail`: `done`
   with id `"tail"` after `tailMs`, if the case has one.
3. `world.json` holds the screen (360 by 800), the app registry (six permitted apps, one of them sensitive and one whose name contains a connective,
   and two that are not permitted; names in every language of the fixtures), and fakes of the two platform matchers that are native code: `numbers`
   (show numbers, hide numbers, click N) and `device` (three phrases, one with a `{text}` slot). The real `NumberCommands` and `DeviceMatcher` are not
   used by these fixtures.
4. The expected list must match **exactly**: same events, same order, same times, same text, same fields.
5. A case with `needs` the platform lacks is skipped and counted.

## How the expected events were made (11.4)

The traces are synthetic: one partial per word (per two to five characters in Japanese and Chinese) every 250 ms from t = 300, revisions put in on
purpose, phrases taken from the reviewed lists of `shared/data/instant-grammar`. They prove the algorithm and the logical-time bounds of spec 10.2; they
prove nothing about how a real recogniser times or revises its results (that needs the recorded traces of phase A-S5).

The expectations are **not** copied from the code. Each case in `scripts/native/lib/stream-cases/` carries a hand-written list of its salient events
(commits, tails, controls, cancels, drops, deferrals, revisions) with the times worked out from the rules of spec sections 4 and 5 (the arithmetic is
written in the comment at the top of `langs.mjs` and in the `note` of the cases). `node scripts/native/stream-fixtures.mjs --write` runs the reference
on every trace and **refuses to write** if one salient event differs from that list. A difference was resolved against the spec: in this first run
it exposed three bugs of the reference and several slips of the cases. What the hand-written list does not name (state, done, final) is frozen from
the reference output after being read, and the test `replay` re-runs every case from the JSON files themselves.

To add a case: write it in `scripts/native/lib/stream-cases/` with its `expect`, run `node scripts/native/stream-fixtures.mjs --write`, read the output,
raise the pinned count in `tests/unit/stream-fixtures.test.mjs`. `--check` fails if the files differ from what the generator writes.

## Where the spec is stricter, wrong or silent (decisions taken while writing the reference)

* **Not built**: speculative planning (owner decision 2; no `speculate`, `adopt`, `discard` events), so no fixtures for it; TOTP; recorded traces.
* **earlyOpen is on by default** (owner decision 1; the spec had off until O-B). Every case writes it; each language has the open-first twin for both.
* **A cancel word in the last clause** (`open mail, no`) ends the queue before it: `control` and `cancel`, and a fence before the word. The transient `no`
  of `no wait` therefore cancels the queue of unrun clauses before `wait` arrives; the result is the same as the retract.
* **A stop word** stops wherever it stands, not only in the last clause (a stricter reading of 7.1).
* **"jangan", "না" and "don't"** are cancel words as well as negations: alone they are a `control`.
* **Text of a clause** is the raw substring of the transcript (not the tokens joined by one space), so that R11 (a span of what was said) holds.
* **Tokens**: Han and kana are one item per code point whatever the language setting, spaced text is words; one rule for mixed text.
* **Verb-last languages** (hi, bn, ur, ja, tr): a cut after the verb is not made while a negation follows in the same stretch of text (stricter than 4.4:
  otherwise "स्क्रॉल मत करो" would run the scroll and send "मत करो" on). A scroll that is complete before the negation is heard still runs (A-now is
  reversible): the negation then revises the clause (`revisedAfterRun`), see the `-negation` cases.
* **A connective that is also a command word** ("再" in zh, "और" in hi) starts the next clause when the clause that starts with it is a command.
* **The memory of the utterance** (the last scroll, the last action for undo) is the one at the start of the utterance with each clause threaded through
  as if it had run, so a clause that ran does not change how itself is classified at the next result.
* **Max clauses**: the 6th clause takes the rest of the text, so a committed A-now clause there can be extended by a connective and revised
  (`core-max-clauses`).
* The §11.2 example trace has a 500 ms gap (1400 to 1900) that `StableText` (350 ms) would treat as the end of the utterance; the traces here keep every gap
  under 350 ms or name `rec`.
