# Updraft real-time voice: the streaming command layer (design spec)

Status: **design only**. Nothing in this document is implemented. It was written from a reading of the code and specs named in section 1; no build,
test or device run was done for it. Every number is marked as one of: **(existing)** a constant or budget already in the code, **(rule)** a value this
spec fixes and a fixture asserts exactly, **(target)** a budget a harness on this machine can assert once the code exists, or **(device)** something only
a phone, a real recogniser or a real provider can show.

Normative words: MUST, MUST NOT, MAY. Where this document and `docs/NATIVE-APPS-SPEC.md` sections 6 and 7 or `shared/spec/driver.md` disagree about
safety, those documents win and this one is wrong.

Reviewed 2026-12-23 by an independent security pass (nothing built or run for it either). It changed: tier B (`open` before the final) is now an
explicit amendment of `shared/spec/driver.md` section 13 that is **off until the owner approves it** (5.1, O-B in section 13); closed back/home/numbers
keep the existing 150 ms hold; rules R10 to R13 (stale recognitions, no words the person did not say, the account latch, device phrases); the
speculation trigger, which as first written would have fired between almost every two partials (9.1); no automatic "show numbers" (7.3); honest
wording of what ambient speech can do (K5); smaller phases with names that no longer collide with the accounts spec (12).

---

## 0. Decisions at a glance

| # | Decision |
|---|---|
| V1 | One platform-neutral, pure state machine, **`ClauseStream`**: input is timed recogniser events, output is timed events. It holds no reference to a screen, a model or anything that can act. Web JS, Kotlin and Swift implement it and pass the same fixtures (`shared/fixtures/voice/*.json`). |
| V2 | An utterance is cut into **clauses**. A boundary exists only where the text to its left is a complete *local* command (the existing `InstantMatcher`). The first clause that is not local starts the **tail task**, which runs to the end of the utterance and is never cut again. So the queue is always `[local clause]* [tail task]?`. |
| V3 | Only a small **reversible allowlist** may run before the utterance is final: scroll, page, again, clear, back, home, numbers on/off (today's early set) and, **only with the owner's written approval of an amendment to driver.md 13** (`earlyOpen`, default off), `open` of a permitted app. Everything else (tap, click N in a multi-clause utterance, type, press, long, drag, any tail task) waits for the final transcript and then takes today's path, with today's confirmations. |
| V4 | A clause that ran is written to a **ledger** and is never issued again by the local path in that utterance, whatever the recogniser later says the text was. |
| V5 | The layer starts actions only through the door that exists (`HostLink.start(Utterance)` on Android, `run()` on the web, `DriveSession.run` on iPhone). No new way to make an `Utterance`, a `GateToken` or a `GatedAction`. Gate, `deviceGate`, token, Actor and confirmation are untouched. |
| V6 | **Speculative planning is `full` flavor only, off by default, behind its own consent line.** It can save at most `stableMs - SPEC_STABLE_MS` (100 ms with defaults) on a planned command. Its reply is held as text in an object that cannot act and is replayed through the normal loop only if the final task text is identical. The honest recommendation is to ship it last and keep it off unless the owner's device numbers show it is worth the cost. |
| V7 | While an utterance is open Updraft does **not speak** (that would taint the person's own sentence, driver.md 16.1). Feedback is a caption, a haptic tick and at most a short tone. |
| V8 | Stop and cancel are recognised in two places: the whole partial (today) and the **last clause** after a confirmed boundary (new). Both can only end something. |
| V9 | `play` flavor gets streaming of local clauses (new: "open settings and scroll down" runs with no model). It gets no tail task, no speculation, no planner. |
| V10 | Timed fixtures are **synthetic** until the owner records real traces on a phone (section 11.4). Budgets asserted on this machine are CPU time of the algorithm and logical time in the traces. Perceived latency is **(device)**. |

---

## 1. What exists today (read, not run)

| Place | What it does now | Limit this spec removes |
|---|---|---|
| `android/core/.../voice/VoiceController.kt` | One recognition at a time. `onPartial`: `SpokenControl` (stop, cancel; whole utterance), taint check, then `EarlyMatcher`. `fire()` runs the **whole partial** as `Utterance.spoken`, **cancels the recognition** and starts a new one. End of speech is `StableText` (350 ms unchanged, 250 to 600) or the recogniser's final; `handle()` starts one run with the whole text. While a run or a confirmation is on, every utterance except stop, cancel and "confirm N" is dropped. | An early command must be the whole utterance; firing throws the rest of the sentence away; a multi-part sentence waits for end of speech and then needs the model. |
| `voice/Early.kt` | `NOW` kinds scroll, page, again, clear run at once; `HOLD` kinds back, home, numbers on/off and "click N" run when the partial was unchanged 150 ms. "confirm N" is never early. | |
| `voice/Voice.kt` `StableText` | The stable-text rule as a clock-driven state machine. | Kept as the end-of-utterance rule. |
| `voice/SpokenControl.kt` | Stop and cancel words in 14 languages, whole utterance, at most 40 characters, polite words dropped. | Extended to the last clause (section 7.1). |
| `voice/Speaker.kt`, taint in `VoiceController` | Anything of a recognition that overlapped Updraft's speech is dropped, also when it arrives late; stop and cancel are still honoured. | Kept unchanged. |
| `core/instant/InstantMatcher.kt`, `shared/data/instant-grammar/*.json` | 14 grammars. Kinds: scroll, page, again, clear, back, home, open, type, press. A phrase with a `tasky` word ("and", "then", ...) is not an instant command. `nospace` grammars (ja, zh) match compactly; ja, tr, hi have verb-final lists (`openFinal`, `typeFinal`, `pressFinal`). | Used as the clause classifier, unchanged. |
| `core/agent/Agent.kt` | `run(Utterance)`: numbers, then `instant.match` on the whole task (`Origin.USER`), else the model loop (8 turns, 14 commands a turn, 3 confirmations). `containedIn(text, task)` is the base of the cross-app rule. | Gains a "done so far" prelude and a deferred verdict for streamed clauses (section 6.3). |
| `core/realtime/*` | The provider-audio conversation (A14): one tool `act(lines)`, empty task, 4 calls a turn. | **Not changed.** This spec is about the recogniser path. A realtime session and the streaming layer are never on at the same time. |
| `js/voice.js`, `js/app.js` | `SpeechRecognition` with `continuous` and `interimResults`. `onStable` (350 ms): `matchEarly` (scroll, page, again, clear), then `voice.cancel(); run(t)`. `onFinal`: `run(t)`. | Same limits as Android. |
| `js/instant.js` | The source the native matchers are ported from; `EARLY` set. | |
| `ios/Packages/GuideCore/.../Session` | `VoiceIntent` (next, repeat, stop, question), `BargeInPolicy`. The guide app never acts. | Gets caption and early next/repeat only (section 12.4). |
| `ios/Packages/ControllerKit/.../Drive` | `DriveSession.heard(text, whileSpeaking)`: `StopWords`, then the confirmation broker. `run(task:)` is the model loop over the HID bridge. `GateKit` has the ported `InstantMatcher` with `matchEarly`. | Streaming of the same allowlist where the bridge can do the action. All **(device)** and behind the owner's 9.7 go/no-go. |
| Spec 4.6 to 4.9, 5; driver.md 13, 16 | Kill switch, voice, speech out, realtime, budgets; the rules the streaming layer must keep. | |

Not verified for this document: whether the snapshot "prebuilt while listening" of spec 5.1 is implemented as a component (it is named there; section
9.2 makes it one), and how any real recogniser on any phone times its partial results.

---

## 2. Rules that do not move

Each has a test named in the phases (section 12). A phase is not done while one of these fails.

| # | Rule |
|---|---|
| R1 | Every action passes `gate`, `deviceGate`, a `GateToken`, the Actor and, where the verdict says so, the confirmation. `ClauseStream` and its drivers get no `Surface`, `Hands`, `ActionExecutor` or `GateToken` type in scope (source scan, as `UtteranceTest` and `VoiceScansTest` do today). |
| R2 | From an unfinished utterance only a clause whose kind is in the allowlist of section 5.1 may run, and only when its verdict is plain `run`. A `confirm` or `refuse` verdict makes the clause wait for the final transcript. No confirmation pill is ever raised from a partial. |
| R3 | send, call, pay, delete, type, type-and-submit, press, tap, long, drag: never before the final transcript, and then with the usual confirmation. In this design that is structural: none of them is in the allowlist, and model-planned commands exist only in the tail task, which starts after the final. |
| R4 | Own-speech taint is unchanged: once Updraft spoke during a recognition, every partial, clause, stable ending and final of that recognition is dropped; the ledger of that recognition is closed; only stop and cancel (whole utterance form) are honoured. |
| R5 | Stop and cancel win at once in every state of section 8, including while a clause runs, while a speculation is in flight, while a confirmation is up and while tainted. They need no model and no network. |
| R6 | Nothing can start that could not start today. The set of things an utterance can cause is: the commands `InstantMatcher` and `NumberCommands` (and, once it exists, `DeviceMatcher`: R13) give for its clauses, and one model run for its tail in `full`. Proven by the equivalence test of section 11.3. Listening is opened only by today's `StartPermit` paths; the wake word still only opens the microphone. |
| R7 | `play` has no class through which model output reaches the Actor (7.7). The tail task, `Speculation` and `PrefetchedStream` live in `src/full` only; `play` gets a scan test that they are absent. |
| R8 | Nothing derived from speech is logged or stored. Perf entries are a stage and a duration. The caption is shown, never persisted. Fixtures hold only scripted phrases. |
| R9 | A realtime session (4.9) and the streaming layer exclude each other. |
| R10 | **A recognition that ended cannot speak again.** Every recognition has an id. When an utterance ends (the recogniser's final **or** `StableText`), the driver cancels that recognition, retires its id and starts a new one, as `handle()` does today. A partial or a final that arrives for a retired id is dropped (`drop(stale)`) before anything reads it. The ledger belongs to one id and is discarded with it, not before. Web: the recognition runs with `continuous`, so the driver reads only results from the utterance's first result index on, and restarts the recognition when the utterance ends (today's `voice.cancel()`). Without this rule the recogniser's own late final, arriving after `StableText` already ended the utterance, would be a "new" utterance and every clause would run a second time. |
| R11 | **Only the person's words go through the door.** The text of every `Utterance.spoken` the driver makes is a raw span of the current transcript. The layer never makes an utterance, a clause or a command from a word list, a correction rule or a guess (so: no automatic "show numbers", no automatic inverse). |
| R12 | Nothing commits before the final, and no speculation or prefetch is made, while a run could not start: a confirmation is pending, the service is not in a state that allows a run, the account `ActionHold` is held (ACCOUNTS-SPEC section 5), or the phone is in a call (PHONE-COVERAGE-SPEC rule G11). |
| R13 | **Device phrases are clauses that never run early.** Once `DeviceMatcher` exists (PHONE-COVERAGE-SPEC 5.1), a span it matches is a clause of kind `device`: it can close a clause to its left, it is never in the allowlist, a phrase with a `{text}` slot takes everything to the end of the utterance like `type`, and a hand-off must be the last clause (else `cancel(rest, failed)` before anything of it runs). Until then the kind does not exist and such words are part of the tail. |

---

## 3. Shape

```
recogniser ──partial/final──▶ ┌──────────────┐ ──commit(clause)──▶ StreamDriver ──▶ HostLink.start(Utterance.spoken(clause))  (existing door)
clock ───────tick 50 ms─────▶ │ ClauseStream │ ──tail(text)─────▶ StreamDriver ──▶ HostLink.start(Utterance.spoken(final), prelude)
speaker ─────speaking on/off▶ │  (pure, no   │ ──control────────▶ VoiceTargets.stop / cancelConfirmation      (existing)
runner ──────done(id, ok)───▶ │   I/O)       │ ──caption/state/earcon──▶ VoiceUi, pill
                              └──────────────┘ ──speculate/discard──▶ Speculation (full only, holds text, cannot act)
```

- `ClauseStream` is the shared algorithm (sections 4 to 7). It never calls anything; it returns events.
- `StreamDriver` is per platform. It turns events into the existing calls and feeds results back. On Android it replaces the body of
  `VoiceController.onPartial`, `onFinal`, `tick`, `fire` and `handle`; start, stop, engine choice, audio hub and error handling stay as they are.
- With the setting off (`n.settings.stream`, default on after the phases pass on a device, off until then) `VoiceController` behaves exactly as today.
  A single-clause utterance MUST behave as today in both settings (fixtures `*-parity-*`).

---

## 4. Segmentation

### 4.1 Data

New files `shared/data/stream-grammar/<lang>.json` for the 14 languages (source in `js/stream-grammar/`, exported by
`scripts/native/export-shared.mjs` as the instant grammar is). They hold word lists only. All matching is on `fold()` of the text (the golden-tested
fold of `js/textnorm.js`, `TextNorm.kt`, `MatchText.swift`).

| Member | Meaning | Example (en) |
|---|---|---|
| `order` | `"vo"` verb first in a command, `"ov"` verb last | `"vo"` |
| `seq` | strong connectives: a new step follows | `then`, `and then`, `after that`, `next` |
| `and` | weak connectives | `and` |
| `prefixConj` | connectives written onto the next word | (ar) `و`, `ف` |
| `converb` | verb forms that end a clause and announce another | (tr) `açıp`; (ja) the `て` forms are already in `openFinal` |
| `starters` | words a command can begin with, beyond the instant grammar's own verbs (`vo` languages) | `tap`, `click`, `send`, `call`, `search`, `turn`, `set`, `play`, `show` |
| `neg` | negation words and forms | `don't`, `do not`, `not`, `never` |
| `retract` | section 7.2 | `no`, `no wait`, `wait`, `hold on`, `scratch that`, `actually` |
| `refer` | section 7.3 | `the other one`, `not that one`, `i mean the other one` |
| `undo` | section 7.4 | `undo`, `undo that`, `take that back` |
| `frames` | optional two-part verbs for `open`, `back` and scroll (German separable verbs) | (de) `["mach","auf"]`, `["ruf","auf"]`, `["geh","zurück"]` |
| `amountTail` | words that only extend a scroll | `a lot`, `more`, `twice`, `a bit` |

Punctuation the recogniser writes is a boundary candidate in every language: `, ; . ! ? 、 。 ， ； ！ ？ ، ؛ ۔ ।` and a line break.

These lists are **starting data written without native review**. Each language needs a reviewer before its streaming is switched on (section 13,
risk K2). A missing or wrong connective never makes anything unsafe: the text simply stays one clause and takes today's path.

### 4.2 Tokens and positions

- Limits **(rule)**: `MAX_UTTERANCE_CHARS` 300 (UTF-16 units of the trimmed transcript; `FollowUpMemory.TASK_CHARS` **(existing)**) and
  `MAX_CLAUSES` 6. Past either limit no further boundary is made: the rest is one clause.
- Spaced languages (all but ja, zh): tokens are the maximal runs between JS white space and punctuation; punctuation marks are kept as marks. A
  position is a token index. The text of a span is its raw tokens joined by one space.
- Compact languages (`nospace` in the instant grammar: ja, zh): a position is a code-point index into a run between punctuation or white space. The
  text of a span is the raw substring. No word segmenter is used (ICU dictionaries differ between JS, the JVM and Foundation; a boundary must not
  depend on them).
- Every test is made on `fold(raw span)`. Offsets are never carried between raw and folded text; clause text in events is always the **raw** span,
  trimmed. This is what the person said, so it is what becomes `Utterance.spoken`.

### 4.3 The classifier

`classify(span, langs, world) -> Local(kind, line) | Control(stop|cancel) | Correction(retract|refer|undo) | null`

1. `SpokenControl.parse` (section 7.1 says where it applies).
2. The correction lists of 4.1, whole span after polite words are dropped.
3. A span that contains a `neg` word or form is `null` (never local). "don't scroll down" does nothing by itself.
4. `NumberCommands.parse` where the platform has numbers: show/hide numbers, click N. "confirm N" is never a clause (it is only read by the
   confirmation, as today).
5. `InstantMatcher.peekKind` and, when it is to run, `match`: `Local(kind, line)`. `again` uses the matcher's own 15 s memory **(existing)**.
6. `frames`: a span that starts with the first part and ends with the second of a frame is classified as that frame's kind with the middle as the
   name (German "mach die Einstellungen auf").
7. R13, when the platform has it: `DeviceMatcher.peek(span)` gives `Local(device, line)`. It is asked **before** step 5, as the agent asks it
   before `InstantMatcher`, with the same "open" tie-break (an installed app of that name wins).

`classify` reads the app registry only through the matcher, as today. It reads no screen content.

### 4.4 Boundaries

Scan left to right from the start of the current clause. A **candidate** is:

- a punctuation mark;
- a `seq` or `and` phrase as whole tokens (spaced), or at a code-point position (compact);
- a token that starts with a `prefixConj` letter and whose rest is a starter or an instant verb (Arabic "وافتح": the boundary is before the token and
  the clause begins at the rest);
- the end of a `converb` form or, in `ov` languages, the end of the longest match of a clause-final verb phrase (`openFinal`, `pressFinal`, scroll
  verbs, back, home) when more text follows that is not one of the grammar's `politeEnd` words;

A candidate becomes a **boundary** only if all of these hold:

1. `classify(left)` is `Local`, a `Correction` or a `Control`, where `left` is the span from the clause start to the candidate. (This is the rule
   that keeps "search for cats and dogs", "send hi to mum and dad" and Chinese "和" inside a word in one piece: the left side is not a command.)
2. The clause kind is not `type` and not a `device` phrase with a `{text}` slot (R13). Such a clause takes everything to the end of the utterance, as
   the matcher does today; it is never cut and never streamed. In `ov` languages, where the text comes before the verb, the cut before a typed text is made only at punctuation, `seq` or a `converb`.
3. No permitted app's folded name contains the three-token window around a connective (an app called "Rock and Roll Radio" is not cut at "and").
4. For an `and` candidate in a `vo` language, the first token to the right is a `starters` word or an instant verb. Until a right token has arrived
   the candidate is **pending** (it closes nothing yet). At the final transcript rule 4 is waived: rule 1 is enough.

The connective itself belongs to neither clause. When a candidate fails, scanning goes on to the next candidate; the clause keeps growing.

The first clause for which `classify` gives `null` at a boundary or at the end is the **tail**: from its start to the end of the utterance, no further
cut. A `Local` clause can never follow the tail.

The whole segmentation is recomputed from scratch on every partial and on the final. Only the ledger (section 5.3) is carried over. That is what
makes revisions simple: there is no incremental state to repair.

### 4.5 Language notes (each is a fixture family, section 11.2)

| Languages | Trap | How the rules above handle it |
|---|---|---|
| zh | no spaces; "和" (and) is inside words; "再" is both "again" and "then" | compact positions; `and` is empty for zh, `seq` is `然后`, `然後`, `接着`, `之后`, `再`; rule 1 decides |
| ja | no spaces; verb last; the て form both ends a clause and links it; negation is in the verb ("開かないで") | `ov`; boundary after a clause-final verb phrase; `neg` forms listed whole; `open` commits only after closure, so the negative form has been seen |
| tr | verb last; negation is a suffix ("aç" / "açma"); the converb "açıp" | `ov`; `neg` lists the negative forms of the grammar's verbs; `converb` list; closure rule |
| hi, bn, ur | verb last, postpositions; hi/ur negation before the verb ("मत खोलो") | `ov`; `neg` words; boundary after the verb phrase |
| de | imperative is verb first but separable verbs put the particle last ("mach X auf"); "nicht" can come last | `vo` plus `frames`; a frame is incomplete until its second part; `open` needs closure, so a trailing "nicht" lies inside the clause and makes it `null` |
| ar | "و" and "ف" are written onto the next word; right-to-left has no effect on token order | `prefixConj` |
| es, pt, fr, id, ru, en | verb first; weak "y / e / et / dan / и / and" also joins nouns | rule 4 (right side must start like a command) before the final |

---

## 5. The commit rule

### 5.1 The allowlist

| Tier | Kinds | Why it may run early |
|---|---|---|
| A-now | `scroll`, `page`, `again`, `clear` (Updraft's own drawings) | Today's `NOW` set. Undone by the opposite scroll; changes no data. |
| A-hold | `back`, `home`, `numbers` (show/hide) | Today's `HOLD` set without "click N". Navigation only. |
| B (`earlyOpen` only) | `open` of an app the person permitted, resolved to exactly one app that is not sensitive | Leaves the app in front untouched; `back` or `home` returns. New before the final, so it gets the strictest rule. |
| never early | `click` (N) inside a multi-clause utterance, `type`, `press`, `tap` (12.5), every `device`, `edit`, `read`, `zoom`, `scrollto` and `set` phrase of the coverage spec (R13), everything model-planned | Not reversible in general, or (device phrases) "pause" and "back one word" are too often the start of a longer sentence. |

**Tier B is an amendment, not a refinement.** `shared/spec/driver.md` section 13 says of early commands: "nothing that opens, types or presses", and
this document's own preamble says driver.md wins. So tier B exists only behind the setting `earlyOpen`, which is **false** in every build until the
owner has (1) approved the amended sentence that phase S1 proposes for driver.md 13 and NATIVE 4.7 and (2) seen the revise-after-run rate of
phase A-S5. With `earlyOpen` false an `open` clause is a barrier until the final (5.2 condition 1), so "open settings and scroll down" runs both
parts at the final, still with no model. Everything else in this spec is unaffected, and every fixture family has cases for both values.

"click N" keeps today's behaviour only when it is the **whole** utterance (150 ms hold), because that is today's rule and the gate still confirms a
risky target. Inside a multi-clause utterance it waits for the final.

Per driver the allowlist is intersected with what the driver can do and what its matcher knows: the web matcher has no back/home/numbers; the iPhone
bridge has what `HidBridgeHands` supports. A fixture names the capabilities it needs.

### 5.2 When a clause commits

A clause is **closed** when a boundary follows it, **tail-open** when it is the last clause of the current partial.
`seen` is the number of consecutive recogniser results in which the clause's folded text and its position in the clause list were the same;
`age` is the time since that text first appeared unchanged.

| Clause | Before the final | At the final |
|---|---|---|
| A-now, tail-open | at once, `seen >= 1` **(existing behaviour)** | run |
| A-hold, tail-open | `age >= HOLD_MS` 150 **(existing)** | run |
| A-now, closed | `seen >= 2`, or `age >= CLOSE_HOLD_MS` 100 **(rule)** | run |
| A-hold, closed | `age >= HOLD_MS` 150 **(existing; a following boundary does not shorten today's hold)** | run |
| B, tail-open | never | run |
| B, closed, `earlyOpen` true | `seen >= 2` **and** `age >= OPEN_HOLD_MS` 250 **(rule)** **and** not in an unstable part (below) | run |
| B, `earlyOpen` false | never | run |
| anything else, and the tail | never | today's path, today's confirmation |

Further conditions, all of them, for any commit before the final:

1. **Order.** Every earlier clause of the utterance is in the ledger as done. A clause that is waiting (not allowlisted, deferred, retracted) is a
   barrier: nothing after it runs before the final.
2. **Not tainted** (R4), no run of another origin going, and none of the conditions of R12 (confirmation pending, service state, account latch, call).
3. **Recogniser stability, when the platform gives it.** Web: a clause that lies wholly inside results marked `isFinal` commits without waiting
   (`seen` and `age` are treated as met; the tier must still be allowed, so `earlyOpen` false still means never). A clause that touches an interim result follows the table. Android and iOS: if the engine reports an
   unstable suffix, a clause that overlaps it does not commit. Whether the engines Updraft uses report this at all is **(device)**; without it the
   table alone applies.
4. **Recogniser confidence, when the platform gives it.** Partials normally carry none. On the final: below `CONF_MIN` 0.5 **(rule)** a held
   speculation is discarded (section 9.1) and the event carries `lowConfidence` so the caption can say "I may have misheard". Confidence never makes
   anything run earlier, and a missing value changes nothing.
5. **Verdict.** The driver runs the clause as `streamed` (section 6.3). If the gate or `deviceGate` says `confirm` or `refuse`, nothing happens now:
   the driver answers `deferred(id)`, the clause becomes a barrier and is judged again at the final in the normal way.

Before the final the recognition is **not** cancelled after a commit (today's `fire()` cancels it). The utterance ends as today: the recogniser's
final, or `StableText` (`stableMs`, 350 default **(existing)**), whichever is first; at that moment the recognition **is** cancelled and its id
retired (R10), as `handle()` does today.

### 5.3 The ledger: never run twice

- On commit the clause is appended: `{ id, kind, line, foldedText }`. `line` is the command line the matcher produced.
- On each new partial the fresh clause list is aligned with the ledger: clause `i` matches ledger entry `i` when the folded text is equal **or** the
  line is equal. If all ledger entries match the first clauses, the frontier is after them and streaming goes on.
- If they do not match, the recogniser has revised text that already ran. The utterance is marked **diverged**: no further commit before the final;
  one event `revisedAfterRun(id)`; nothing is undone and nothing is run again.
- At the final, in a diverged utterance: each ledger entry consumes, in order, the first not yet consumed final clause with the same line (a
  multiset match). Consumed clauses are done. What is left is what the person finally said and has not been done; it runs by today's rules. A ledger
  entry that matched nothing is reported once in the caption ("Done before the text changed: scroll down") and counted (`VoiceStage.REVISED_AFTER_RUN`,
  a count, no text).
- An **amount tail** after a committed scroll ("scroll down" ran, then "a lot" arrives): the fragment is dropped with `drop(orphan)`; it never becomes
  a task. (Today it would start a new recognition and be sent to the model as the task "a lot".) A later phase may map it to `again`; not in this spec.
- The ledger is **closed** (no further commit) when the utterance ends, on stop, on taint and when listening stops, and it is **discarded only
  together with its recognition id** (R10). An event for a retired id never reaches the alignment above.

Why this is acceptable: only allowlisted, reversible kinds can be in the ledger, so the worst outcome of a revision is one scroll, back, home or
app-open the person did not quite ask for, shown in the caption. The rate is **(device)** and is the main number that decides `OPEN_HOLD_MS`.

---

## 6. The queue

### 6.1 Order

Clauses run strictly in utterance order, one at a time. The driver reports `done(id, ok)`; the next eligible clause commits on the following event or
tick. If a clause fails (`ok` false: refused, target gone, stopped), the rest of the utterance is **not** run: `cancel(rest, failed)`, the `FAILED`
tone, and the caption says which part failed. Running later parts on a screen the earlier part did not reach would be guessing.

### 6.2 At the final

1. Align the ledger (5.3).
2. Remaining local clauses run in order, each as its own start through the existing door, with `Origin.USER` and today's confirmations.
3. If a tail exists:
   - `full`: one model run. Its task is the **whole final transcript** (the person's own words, so `containedIn` and the cross-app rule mean what
     they mean today), with a prelude (6.3) listing what was already done so the planner continues instead of starting over.
   - `play`, in its acting mode *Do what I say*: no run. The caption and the answer card say that the part was not understood ("I did: open
     Calendar. I can't do this part here: ..."), with the tail text shown, never spoken, and not shown when the app in front may not be read. Because
     the person spoke, one catalog sentence is also said aloud (the not-understood sentence of NATIVE-APPS-SPEC 4.14 when nothing ran). In Guide and
     Dry-run `play` has a model that explains or rehearses (it never acts), so there the tail goes to the host as any spoken request does, without a
     prelude, and is answered in the words of that mode.
   - Every clause runs in the mode the person chose (NATIVE-APPS-SPEC 4.14): in Guide a clause is never streamed, in Dry-run a streamed clause is
     deferred (its verdict is a simulation) and is rehearsed at the final. A clause that ends with an outcome (a refusal, a rehearsal, nothing to do,
     a failure) is told with the same catalog sentences as any run, after the run is released; a deferred clause is told nothing, because nothing
     happened yet. A sentence dropped because nothing can start (no service, the notice not agreed to, an account screen open) is told why, not only
     with the failure tone.
   - web: as `full` on the practice phone, by the existing `run()`.
4. A single-clause utterance is exactly today's `handle()`.

### 6.3 What the run side gains (Android names; the others mirror them)

| Addition | Where | Rule |
|---|---|---|
| `VoiceTargets.startClause(u: Utterance, streamed: Boolean): ClauseStart` | `:core` voice | `streamed = true` means: instant path only; a `confirm` or `refuse` verdict returns `DEFERRED` and raises no pill, records no refusal. Returns `STARTED`, `DEFERRED` or `FAILED`. |
| `RunPrelude(done: List<String>)` | `:core` agent | The command lines already run for this utterance (at most 6, each at most 120 characters). Constructor internal; made only by the voice code (scan test). It is put into the first turn's context as "Already done for this request: ...". It carries no authority: lines in it are not re-run and loosen nothing in the gate. |
| `HostLink.start(u, prelude)` | `:app` service | The one door, with one optional argument. `UtteranceTest`, `KillSurfacesTest`, `VoiceScansTest` are extended, not relaxed. |
| `VoiceTargets.runEnded` callback into the driver | `:core` voice | Feeds `done(id, ok)`. |

`Utterance.spoken(clauseText)` for a streamed clause is the raw clause span: words of the person from the microphone they opened, exactly as an
early command's text is today.

---

## 7. Stop, cancel and corrections

### 7.1 Stop and cancel (R5)

`SpokenControl.parse` is applied, in this order, on every partial and on the final, **before** the taint check and before anything else:

1. to the whole text (today);
2. to the last clause, when a boundary precedes it or the ledger is not empty ("open settings and scroll down, stop").

Form 2 is not applied while tainted (Updraft's own sentence may end in such a word; form 1 stays, as today).

- `STOP`: `VoiceTargets.stop()` (stream, gesture, confirmation, speech), queue cleared, speculation discarded, ledger closed, the recognition is
  cancelled and restarted. Nothing else of that utterance runs.
- `CANCEL`: a pending confirmation is answered no; else a run that is going is stopped; in both cases the queue is cleared and speculation discarded.

Both are evaluated on the event that carries them, not on a tick. Budget: section 10.

### 7.2 Retract ("no", "wait", "hold on", "scratch that")

A `retract` clause at position `i` makes every clause before it that has **not run** ineligible, and discards speculation. It is a pure function of
the current transcript: if a later partial no longer contains the retract word, the clauses are eligible again (nothing ran meanwhile because a
retracted clause is a barrier). A clause already running finishes (one gesture is atomic; to end it the word is "stop"). Clauses after the retract
are a new queue: "open settings, no wait, open mail" opens only Mail if Settings had not been committed, and opens Mail after Settings if it had.
Nothing is undone automatically.

A retract word counts only as a whole clause or at the start of a clause, never inside a `type` clause or a tail ("type no problem" types "no
problem"; "search for no man's sky" is a tail).

### 7.3 Referential corrections ("no, I mean the other one", "not that one")

They need the screen and the history, so they are never local. The layer does one safe thing: it retracts (7.2). It does **not** issue
`show numbers` by itself: that would be a command the person did not say (R11), and the only maker of a spoken utterance is the person's own
text (driver.md 13). Where the platform has the number overlay the caption says "Say: show numbers". In `full` the clause is then a tail and
goes to the planner at the final with the prelude; in `play` the caption asks for a number.

### 7.4 Undo ("undo", "undo that")

Local undo exists only for the last **streamed or instant** action of this listening session, within `UNDO_WINDOW_MS` 15 000 **(rule, equal to
`REPEAT_WINDOW_MS`)**, and only while the app in front is the one it ran in:

| Last action | Inverse (a normal command, gated as any other) |
|---|---|
| scroll, page | the same scroll with the opposite sign |
| show numbers / hide numbers | the other one |
| open, back, home, clear | none: catalog sentence "I can't undo that. Say back or home." |
| anything else (tap, type, a model run) | not local. `full`: it is a tail task like any sentence and passes the gate; `play`: "I can't undo that here." |

The inverse scroll is tier A-now. Undo never un-sends, un-types or un-deletes anything. Implementation shape (R11): `undo` is a matcher kind
beside `again`, resolved inside the instant path of the agent from the same 15 s memory; the driver passes the person's raw clause ("undo that")
through the door like any other clause and never writes the inverse command itself.

### 7.5 A touch

A touch outside Updraft's windows pauses a run **(existing)**; in addition it clears the queue and discards speculation.

---

## 8. Listening states (continuous listening, visibly)

Continuous listening already exists for the pill microphone (`ListenOrigin.PILL_MIC`) and is reserved for the wake word. This spec adds no way to
start it and keeps every way it ends (stop, lock, the five-minute rule of driver.md 16.9, `MAX_QUIET_RESTARTS`). It adds states the person can see.

| State | Pill and caption | Microphone | What speech can do |
|---|---|---|---|
| `OFF` | no mic mark | closed | nothing |
| `LISTENING` | steady mic, "Listening" | open, no text yet | start an utterance |
| `HEARING` | live caption of the partial; the clause being judged is underlined | open | everything in sections 4 to 7 |
| `ACTING` | caption with the running clause highlighted and a tick on finished ones | open, same utterance | more clauses, retract, stop, cancel |
| `THINKING` | "Working: <tail text>" (text shown only if the app in front may be read) | open | stop, cancel, "confirm N"; any other utterance is dropped and the caption says "Busy. Say stop to interrupt." **(existing rule, now shown)** |
| `CONFIRM` | the confirmation pill **(existing)** | open | "confirm N", cancel, stop |
| `SPEAKING` | "Speaking" | open, tainted | stop, cancel (whole utterance form) |
| `PAUSED` | "Paused" **(existing)** | as today | as today |

Rules:

- The caption is in Updraft's own overlay window, `FLAG_SECURE`-neutral as the pill is today, never written to a log, cleared 1.5 s after the
  utterance ends.
- One-shot listening (`ASK_MIC`) uses the same states and closes after the utterance, as today.
- An utterance spoken during `THINKING` is not queued for later. Queuing speech the person cannot see being held is how surprising actions happen;
  dropping it visibly is today's rule and stays.

### 8.1 Immediate feedback

| Moment | Feedback | Bound |
|---|---|---|
| first partial of an utterance | caption appears | same frame as the event **(target: under 16 ms of main-thread work)** |
| a clause commits before the final | haptic tick; caption highlight; optional tone `TICK` (new `Earcon`, at most 40 ms, off by default) | with the commit event |
| utterance taken at the final | `HEARD` tone **(existing)** | |
| clause failed, part not understood | `FAILED` tone **(existing)** and caption | |
| retract, cancel | caption strikes the cancelled clauses through | |

No text-to-speech during an open utterance (V7). A `say` produced by a streamed instant command is shown in the caption and not spoken; speech
resumes for runs that start at or after the final. Whether a 40 ms tone is ever transcribed as a word by a recogniser is **(device)**; that is why
it is off by default and the haptic is the default cue.

---

## 9. Speculation and prefetch

### 9.1 Speculative planning (`full` only, off by default)

Purpose: begin the model request for a tail task before the end-of-speech rule fires.

**Trigger.** All of: the setting is on and consented; flavor `full`; a provider with a consented host is set; not data saver; a tail exists; every
clause before it is done and the screen has settled since; the transcript has been unchanged for `SPEC_STABLE_MS` **(rule: 250 ms, and never less
than the 90th-percentile gap between two partials that phase A-S5 measured for the engine in use; with no measurement for the engine there is no
speculation)**; the tail has at least 3 tokens (6 code points in compact languages); not tainted; no retract or negation word anywhere in the
utterance; none of the conditions of R12; listening was opened by a touch, not by the wake word; the app in front is permitted, is not sensitive and
its screen is not a credential screen or a protected surface; a normal run for this text would send **no frame** on its first turn and would have
nothing to ask before its first request; caps not reached.

Why 250 and not 150: the synthetic traces of 11.4 assume a partial every 200 to 350 ms. A 150 ms window is over between almost any two words, so
the first version of this rule would have sent the first three words of nearly every planned sentence to the provider, and then the first few more,
before the person had finished either. A speculation is worth sending only in a pause that is longer than the recogniser's own rhythm.

**What is sent.** Exactly the first-turn request the final would send, built by the same code: system prompt, model view of the current screen,
task = the whole transcript so far, prelude, the same output limit. Never a frame. Nothing more than a normal run sends, but earlier, and possibly
for words the person goes on to change or would never have finished ("send mum the code is ..."). That is the cost the consent text states.

**Holding.** The reply stream is read into `Speculation`, a class in `src/full` whose only fields are the request key, a text buffer (at most
`MAX_TOOL_LINES_CHARS` 2000 **(existing)**) and a cancel handle. It has no parser, no gate, no surface, no speaker. Nothing in it is shown, spoken
or run. ALL its lines are held, including `say`, `point` and `answer`.

**Adoption.** At the final, the speculation is adopted only if **all** hold: `fold(final transcript) == fold(speculated transcript)`; the ledger is
the same; the screen signature now equals the one that was sent (window id, app in front, table hash); final confidence is absent or at least
`CONF_MIN`; not tainted; not diverged; no stop, cancel, retract or touch since; the buffer did not overflow and the provider did not end the reply
for length (a reply cut short is discarded, never adopted, so a half line can never reach the parser). Adoption means: the normal `Agent.run` starts for the final
utterance, and its first turn reads its text from `PrefetchedStream` (the buffer, then the live rest of the same HTTP stream). From the parser on,
everything is the normal loop: `LineParser`, re-resolution on the live observation, gate, `deviceGate`, token, Actor, confirmation, the loop bounds.
An adopted line has `Origin.MODEL` exactly as if it had arrived after the final.

**Discard.** In every other case the HTTP stream is cancelled, the buffer is dropped, and the final starts a normal run. A discarded reply is never
parsed.

**Caps (rule).** At most 2 speculative requests per utterance, 6 per minute, 200 per day; one in flight at a time; the held reply at most
`MAX_TOOL_LINES_CHARS`. The request carries the normal run's output limit, not a smaller one: a different limit would make the adopted reply a
different reply from the one the final would have got. The count is shown in Diagnostics.

**What it buys, honestly.** The request leaves at 250 ms of silence instead of at `stableMs`. Saving per planned command: at most
`stableMs - SPEC_STABLE_MS`, so 100 ms at the default 350, 350 ms for a person who set 600, and nothing when the recogniser's own final arrives first.
Against a median of 900 ms from end of speech to first action (spec 5.1), that is about a ninth at the default. **Cost:** each time the person goes on speaking
after a 250 ms pause, one request is wasted (its input tokens are billed by the provider; the cached system prefix makes the screen table the main
cost). The worst case under the caps is three first-turn requests for one utterance instead of one. The real discard rate is **(device)**.
Recommendation: **do not build A-S6** unless the numbers of A-S5 show a median saving of at least 150 ms for the owner's own `stableMs` and a
discard rate under 30 %. At the default settings the feature costs a consent screen, provider money and early disclosure of speech for a tenth of a
second.

**Consent copy (draft, English; catalog keys `n.stream.spec.*`; shown as its own switch under the provider, never pre-ticked):**

> **Think ahead while I speak**
> Updraft can send your request to *{host}* a moment before you finish speaking, so it can answer sooner. If you keep talking or change your mind,
> that early request is thrown away, but *{host}* has already received those words and the screen text, and may bill you for it. Updraft never acts
> on an early answer until you have finished speaking, and it still asks before risky steps. At most 2 early requests per sentence and 200 per day.
> Off: Updraft waits until you have finished.

Changing the text asks again (the consent is stored with the text version, as the accessibility disclosure is).

### 9.2 Prefetching the screen table (all flavors, nothing leaves the device)

`ScreenPrefetch`: while the state is `LISTENING`, `HEARING` or `ACTING`, keep the newest raw snapshot, its model view and the prompt text ready.
Rebuild on a screen-change event, debounced 100 ms, at most 5 per second; drop it when listening stops, on lock and when the app in front changes to
one that is not permitted. It is a cache of what a run would build anyway, in memory only, built under the rules a run reads the screen with: nothing is built for a protected
surface, a credential screen or an app that is not permitted, nothing while R12 holds, and never a frame. A run never trusts it: the Actor re-resolves and
re-checks on the live screen as it does today (6.6), and a run whose prefetch signature differs from the live one rebuilds.

Also warmed at listening start **(existing rule 5.2.5)**: the provider connection (`Hosted.warm`), grammars for the active languages, the stream
grammar, the registry.

iPhone: the "table" is the OCR table of the newest frame; prefetch means running OCR on frame arrival while listening instead of at run start.
Cost and heat are **(device)**.

---

## 10. Numbers

### 10.1 Constants

| Name | Value | Kind |
|---|---|---|
| `TICK_MS` | 50 | existing |
| `HOLD_MS` (tail back, home, numbers, whole-utterance click N) | 150 | existing |
| `STABLE_MS` (end of utterance; user range 250 to 600) | 350 | existing |
| `CLOSE_HOLD_MS` (closed tier A-now; closed A-hold keeps `HOLD_MS`) | 100 | rule |
| `OPEN_HOLD_MS` (closed tier B, `earlyOpen` only) | 250 | rule |
| `earlyOpen` | false | rule, until O-B |
| `SEEN_MIN` (closed clauses) | 2 results | rule |
| `SPEC_STABLE_MS` | 250, or the measured p90 gap between partials if larger | rule |
| `CONF_MIN` | 0.5 | rule |
| `MAX_CLAUSES` / `MAX_UTTERANCE_CHARS` | 6 / 300 | rule |
| `UNDO_WINDOW_MS` | 15 000 | rule |
| Speculation caps | 2 per utterance, 6 per minute, 200 per day | rule |
| Caption clear | 1 500 ms after the utterance | rule |

### 10.2 What a harness on this machine can assert

**Logical time** (exact, from the fixtures; the clock is the trace's):

| From | To | Bound |
|---|---|---|
| partial that completes a tier A-now tail clause | `commit` | 0 ms (same event) |
| partial that completes a tier A-hold tail clause | `commit` | 150 ms, on a tick: at most 200 ms |
| second result that shows a closed tier A-now clause | `commit` | 0 ms; with one result only: 100 ms, at most 150 ms on a tick |
| result that closes a tier A-hold clause | `commit` | 150 ms from its text first appearing, at most 200 ms on a tick |
| result that closes a tier B clause, `earlyOpen` true | `commit` | 250 ms, at most 300 ms on a tick |
| any `open` clause, `earlyOpen` false | `commit` | at the final only |
| event of a retired recognition id | `drop(stale)` | 0 ms, and no other event |
| event that carries stop or cancel | `control` and queue empty | 0 ms (same event) |
| final | first remaining clause committed or tail started | 0 ms (same event), when no clause is running |

**CPU time** (targets; to be set from a first measurement when the code exists, then asserted with the CI multiplier the existing budget tests use):

| Stage | JVM median / p95 | Node median / p95 | Swift |
|---|---|---|---|
| `ClauseStream.onPartial`, 12-token transcript, 2 languages active | 1 ms / 5 ms | 2 ms / 8 ms | same target; **not measurable here** |
| same, 300 characters, 6 clauses, compact language | 3 ms / 12 ms | 5 ms / 20 ms | |
| stop word on a partial to `control` event | 0.3 ms / 2 ms | 0.5 ms / 3 ms | |
| replay of the whole fixture set (at least 168 traces) | under 2 s | under 3 s | |

These follow from the existing budgets (gate 0.3 / 2 ms, instant decision to action 60 / 150 ms) and from the fact that a partial runs the instant
matcher at most once per candidate (at most 6 clauses times 2 languages). They are targets, not measurements.

**There is no Swift toolchain on this machine** (checked: no `swift` on the path). The Swift harness is written here and run on the Mac runner with
the other Swift tests (`ios/VERIFY-ON-MAC.md`); "Linux Swift" can assert the same fixtures if a runner with the toolchain is added.

### 10.3 What needs a device

| Quantity | Target to check | Why not here |
|---|---|---|
| Spoken word to partial text (recogniser lag) and partial cadence | unknown; record it first | property of each engine and phone |
| Last word of a scroll clause to the scroll moving | median 450 ms, p95 900 ms | recogniser lag plus the existing 60 / 150 ms |
| Closed `open` clause: last word to app visible | median 1.5 s, p95 2.5 s | lag + 300 ms + the existing 900 / 1 500 ms step |
| Revised-after-run rate | under 1 in 100 streamed clauses; if higher raise `OPEN_HOLD_MS` or drop tier B | recogniser behaviour |
| Speculation discard rate and saved time | decide the default from it | people pause differently; provider timing |
| Tone or haptic inside an open recognition | no inserted words in 50 trials per language | acoustics |
| Echo: Updraft's tone or TTS tail tainting the next utterance | as today's checklist | acoustics |
| Battery and heat of continuous listening with prefetch (and OCR on iPhone) | under 3 % of one core idle, as the wake word target | hardware |
| Worked example, "open settings, scroll down and tap wifi" (about 3 s of speech) | today in `full`: first action about 1.25 s after the last word (350 + 900), all three done about 2.7 s after it. Streaming with `earlyOpen`: Settings open and scrolled **before** the last word; the tap about 0.4 s after it with 12.5, about 1.3 s with the model. Streaming without `earlyOpen` (the default): nothing before the last word; open and scroll run at the final with no model (about 0.35 s, then 0.9 s and 0.25 s), the tap as above | sums of the budgets of spec 5.1 and this section; a calculation, not a measurement |

---

## 11. Shared fixtures and harness

### 11.1 Files

```
shared/fixtures/voice/README.md       format, harness rules, how to add a case
shared/fixtures/voice/core.json       language-neutral rules (taint, stop, order, ledger, caps), English text
shared/fixtures/voice/<lang>.json     en es hi pt id ar fr bn ru ja zh de tr ur  (14 files)
shared/fixtures/voice/world.json      the fake world all three harnesses share
```

All non-ASCII text is written as `\uXXXX` (as `shared/fixtures/workflows` does) so no tool can alter it.

### 11.2 Format

```json
{ "id": "en-open-scroll-tail", "lang": "en", "langs": ["en"],
  "needs": ["open", "scroll"], "flavor": "full",
  "config": { "stream": true, "earlyOpen": true, "stableMs": 350, "speculate": false },
  "in": [
    { "t": 0,    "k": "listen" },
    { "t": 300,  "k": "partial", "text": "open" },
    { "t": 620,  "k": "partial", "text": "open settings" },
    { "t": 900,  "k": "partial", "text": "open settings and" },
    { "t": 1150, "k": "partial", "text": "open settings and scroll" },
    { "t": 1400, "k": "partial", "text": "open settings and scroll down" },
    { "t": 1900, "k": "partial", "text": "open settings and scroll down then turn on wifi" },
    { "t": 2300, "k": "final",   "text": "open settings and scroll down then turn on wifi", "conf": 0.91 }
  ],
  "out": [
    { "t": 300,  "e": "state",  "s": "HEARING" },
    { "t": 1150, "e": "commit", "id": 1, "text": "open settings", "kind": "open", "line": "open \"Settings\"", "phase": "partial" },
    { "t": 1150, "e": "state",  "s": "ACTING" },
    { "t": 2050, "e": "done",   "id": 1, "ok": true },
    { "t": 2050, "e": "commit", "id": 2, "text": "scroll down", "kind": "scroll", "line": "scroll 180 400 300", "phase": "partial" },
    { "t": 2300, "e": "done",   "id": 2, "ok": true },
    { "t": 2300, "e": "final" },
    { "t": 2300, "e": "tail",   "task": "open settings and scroll down then turn on wifi", "prelude": ["open \"Settings\"", "scroll 180 400 300"] },
    { "t": 2300, "e": "state",  "s": "THINKING" }
  ] }
```

(This case has `earlyOpen` true. Its twin with `earlyOpen` false has no `commit` before 2300: both clauses and the tail start at the final.
Read against 5.2: "open settings" is closed at 1150, when "scroll" shows that the weak connective starts a command; by then it has been
seen unchanged in three results over 530 ms. "scroll down" is complete at 1400 but waits for clause 1, which the fake world finishes 900 ms after
its commit. The scroll line is illustrative: the reference implementation writes the real one.)

Input kinds: `listen`, `partial` (`text`, optional `finalPrefix` for the web's `isFinal` part, optional `unstableFrom`, optional `rec` = recognition
id, default the current one), `final` (`text`, optional `conf`, optional `rec`), `hold` (`on`: R12), `speaking` (`on`), `touch`, `screen` (a new signature), `stopListening`. Output kinds: `state`, `commit`, `deferred`, `done`, `cancel`
(`ids`, `why`), `revisedAfterRun`, `drop` (`why`: `tainted`, `orphan`, `busy`, `stale`, `held`), `control` (`stop` or `cancel`), `tail`, `notUnderstood`,
`speculate`, `adopt`, `discard`, `final`. Captions and tones are derived from these and are not in the fixtures.

Harness rules (identical on the three platforms, written once in the README):

1. The clock is the trace's. A tick is delivered every 50 ms from the first event to 1 000 ms after the last, events before ticks at equal times.
2. The fake world (`world.json`): a screen size of 360 by 800, a registry of six permitted apps and two that are not, one app whose name contains a
   connective, a per-kind run duration (scroll 250, page 250, back 300, home 300, open 900, numbers 50, others 300; from the step budgets of spec 5.1),
   a per-case list of verdict overrides (`confirm`, `refuse`, `fail`) and the model as a scripted text.
3. The expected list must match **exactly**: same events, same order, same times, same text. A difference is a bug in the implementation, not in the
   case, unless the spec is wrong.
4. A case with `needs` the platform lacks is skipped and counted; the count per platform is pinned so a silent skip of everything fails.

### 11.3 Coverage

At least **12 cases per language (168) plus 36 in `core.json`**:

| # | Per language |
|---|---|
| 1 | single tier A clause: identical to today (`parity`) |
| 2 | single `open`: runs at the final only (`parity`) |
| 3 | two local clauses with a strong connective, the first of tier A; the first runs before the final. The same with `open` first, once per `earlyOpen` value |
| 4 | two local clauses with the weak connective; pending until the right side starts like a command |
| 5 | three parts with a tail; `full` and `play` expectations |
| 6 | the recogniser revises a clause before it committed: runs once, in its final form |
| 7 | the recogniser revises a clause after it ran: `revisedAfterRun`, no second run, the rest by the final |
| 8 | retract before and after the commit |
| 9 | stop in last-clause position while a clause runs |
| 10 | `type` with a connective inside the typed text: one clause, nothing before the final |
| 11 | negation: nothing local |
| 12 | the language's trap from 4.5 (zh "和" inside a word and "再"; ja て chain and negative form; tr `açıp` and `açma`; hi/bn/ur verb-final chain; de frame and trailing "nicht"; ar `prefixConj`; a noun list joined by the weak connective for the others) |

`core.json`: taint at each point of an utterance (before, between clauses, after a commit, late final); stop and cancel in every state of section 8;
`confirm` and `refuse` verdict on a streamed clause (deferred, no pill before the final); a failing clause cancels the rest; order under slow runs;
`MAX_CLAUSES` and the length limit; undo inside and outside the window and after an app change; amount tail; a touch; an utterance during `THINKING`;
web `finalPrefix`; `unstableFrom`; speculation trigger (incl. no trigger inside the partial rhythm, on a sensitive app, with a negation, after a
wake-word start), each discard reason incl. a reply cut for length, adoption, each cap; app name with a connective; streaming off equals today;
R10: the recogniser's final arriving after `StableText` ended the utterance, and a partial of a retired id (`drop(stale)`, nothing runs twice);
R12: `hold` on during an utterance (no commit, the final is dropped with `drop(held)`); R11: a referential correction produces no `commit`;
`earlyOpen` false: no `open` commit before the final in any trace.

Two property tests beside the fixtures, on each platform:

- **Equivalence (R6).** For every case without `revisedAfterRun`, the ordered command lines run with streaming on equal those of the reference
  "final only" runner on the final transcript (segment the final, run local clauses in order, then the tail).
- **Prefix safety (R2, R3).** For every case and every prefix of its input cut before the `final` event, no `commit` has a kind outside the
  allowlist (which excludes `open` when `earlyOpen` is false) and no `tail` or `adopt` event exists.
- **Own words (R11).** For every `commit` and `tail` event, its text is a substring of the raw text of an input event of the same recognition id.
- **Once (V4, R10).** Replaying any case with its `final` event delivered twice, or with every input event of the utterance appended again under
  the same recognition id after the utterance ended, adds no `commit`, `tail` or `adopt` event.

### 11.4 Where the traces come from

- **Now: synthetic.** Written by hand: one partial per word (per two to four characters for ja and zh) every 200 to 350 ms, revisions put in on
  purpose. Phrases are taken from the reviewed lists in `shared/data/instant-grammar` wherever possible. The expected events are produced by the JS
  reference implementation (`node scripts/native/stream-fixtures.mjs --write`), read by a person against this spec, then frozen; a test fails if a
  regenerated file differs. Synthetic timing proves the algorithm and the budgets of 10.2. It proves nothing about real recognisers.
- **Later: recorded (owner, device).** A debug-only screen in the `full` debug build shows a scripted phrase from a fixed list, records the text and
  arrival time of every partial and the final for that phrase, and exports JSON. Only the scripted list can be recorded; nothing is recorded in
  normal use. Files are reviewed before commit and go to `shared/fixtures/voice/recorded/<lang>-<engine>.json` with expected events regenerated the
  same way. At least 20 phrases per language the owner can speak or have spoken.

### 11.5 Harness entry points

| Platform | Test | Runs here |
|---|---|---|
| Web | `tests/unit/stream-fixtures.test.mjs`, `tests/unit/stream-budget.test.mjs` (`npm test`) | yes |
| Android | `android/core/src/test/kotlin/dev/updraft/core/voice/stream/StreamFixturesTest.kt`, `StreamBudgetTest.kt`, `StreamScansTest.kt` (`:core:test`) | yes (JVM) |
| iOS | `ios/Packages/GateKit/Tests/GateKitTests/StreamFixturesTests.swift` (resources copied by `scripts/native/ios-sync-resources.mjs`) | **no**: Mac runner |

---

## 12. Phases

Each phase is for one coding agent, touches only the paths listed and leaves every existing test green. Order: S0a, then S0b, VW1 and A-S1 in
parallel (S0b touches only language files), the rest in sequence per platform. A phase that changes behaviour on a phone adds its lines to
`docs/DEVICE-TEST-CHECKLIST.md`. The web phases are called VW1 and VW2 because the accounts spec already has W1 to W5.

Files shared with the accounts and phone-coverage specs (the full list and the rule are in `docs/PHONE-COVERAGE-SPEC.md` section 9.1; **at most one
running phase may edit such a file, and a phase that finds an unexpected change in one stops and reports**): `js/app.js` (VW1, VW2),
`android/core/.../agent/Agent.kt` (A-S2, A-S4), `android/core/.../voice/**` (A-S1, A-S2), `shared/data/native-locales/en.json` (A-S3a, A-S6),
`docs/NATIVE-APPS-SPEC.md` and `shared/spec/driver.md` (S1), `docs/DEVICE-TEST-CHECKLIST.md` (A-S5). If coverage phase C1 has not landed when A-S1
is built, classifier step 7 (R13) is an interface with an empty implementation and C1 fills it.

### 12.1 Shared

| Phase | Scope | Paths | Done when |
|---|---|---|---|
| **S0a** Reference and English | `ClauseStream` in JS (pure, no DOM); the English stream grammar; fixture generator; `world.json`; `core.json` (at least 36 cases with the additions of 11.3) and the 12 English cases; the four property tests; README | `js/stream.js`, `js/stream-grammar/en.js`, `shared/data/stream-grammar/en.json`, `scripts/native/export-shared.mjs`, `scripts/native/stream-fixtures.mjs`, `shared/fixtures/voice/README.md`, `core.json`, `en.json`, `world.json`, `tests/unit/stream-fixtures.test.mjs`, `tests/unit/stream-budget.test.mjs`, `tests/unit/native-fresh.test.mjs` | `npm test` green; fixtures regenerate byte-identically; equivalence, prefix-safety, own-words and once tests pass; Node budgets of 10.2 asserted |
| **S0b** The other 13 languages | Stream grammar data and 12 cases per language. May be split further by language between agents: each language is two files of its own | `js/stream-grammar/<lang>.js`, `shared/data/stream-grammar/<lang>.json`, `shared/fixtures/voice/<lang>.json`; the pinned case count in `tests/unit/stream-fixtures.test.mjs` is raised once, by the coordinator, when all languages are in | 12 cases per language present; every list marked "not reviewed by a native speaker" in its file header; the generator and the property tests pass unchanged |
| **S1** Spec merge | Sections 4.7, 5.1 and 13 of `docs/NATIVE-APPS-SPEC.md` and a new section 17 of `shared/spec/driver.md` point here and restate R1 to R13. For tier B it writes the proposed amendment of driver.md 13 ("nothing that opens, types or presses, except `open` of a permitted, non-sensitive app under REALTIME-VOICE-SPEC 5.2 when `earlyOpen` is on") as a **marked proposal** that takes effect only with the owner's approval (O-B). If A-S6 is ever built, NATIVE 7.5 gains: "with *Think ahead* on, your words and the screen text may reach the provider shortly before you finish speaking" | those two files | reviewed; apart from the marked tier-B proposal no rule of driver.md 13 or 16 is weakened |

### 12.2 Web

| Phase | Scope | Paths | Done when |
|---|---|---|---|
| **VW1** Wire | `Voice` passes `finalPrefix`; `app.js` drives `ClauseStream` on the practice phone (allowlist: scroll, page, again, clear); streamed clauses do not cancel the recognition; setting `stream` | `js/voice.js`, `js/app.js`, `js/store.js` (setting only), `tests/unit/voice.test.mjs`, `tests/unit/p3-voice-notify-perf.test.mjs` | existing voice tests green; a new unit test drives `app.js` callbacks with a fake recogniser through two fixtures; setting off is today's behaviour |
| **VW2** Caption and states | Live caption with clause highlight, the states of section 8, strike-through on retract; catalog strings in the web locales | `js/app.js`, `css/*`, `locales/*`, `tests/e2e/*voice*` | e2e with a fake `SpeechRecognition` shows the caption states; bundle size and cold-request budgets of `tests/perf/budgets.json` still hold |

### 12.3 Android

| Phase | Scope | Paths | Done when |
|---|---|---|---|
| **A-S1** Core port | `ClauseStream`, stream grammar loader, ledger, in `:core`, pure | `android/core/src/main/kotlin/dev/updraft/core/voice/stream/*`, `android/core/src/main/resources/**` (data copy), `android/core/src/test/kotlin/dev/updraft/core/voice/stream/*` | all fixtures pass on the JVM; JVM budgets of 10.2; scan: the package imports nothing from `act`, `driver`, `provider`, `agent` except `Utterance` |
| **A-S2** Controller | `StreamDriver` inside `VoiceController`; `VoiceTargets.startClause`; deferred verdict in the instant path of `Agent`; last-clause stop and cancel; setting off equals today | `core/voice/VoiceController.kt`, `core/voice/SpokenControl.kt`, `core/voice/Perf.kt` (new stages), `core/agent/Agent.kt` (instant path only), their tests | every existing `VoiceControllerTest`, `SpokenControlTest`, `ReviewA15*Test` green unchanged; new tests replay `core.json` through `VoiceController` with `VoiceFx` fakes: taint, stop in every state, deferred confirm, order |
| **A-S3a** Service and UI | `HostLink.start(u, prelude)` wiring for clauses; recognition ids and `drop(stale)` at the engine boundary (R10); caption in the pill overlay; states; haptic; `TICK` tone; native locale strings | `android/app/src/main/kotlin/dev/updraft/android/service/*` (not `ActionExecutor.kt`), `.../overlay/*`, `.../voice/*`, `core/voice/Earcons.kt`, `shared/data/native-locales/en.json`, `android/app/src/test/**` | Robolectric: caption states, no caption text in logs (logging-ban test), `KillSurfacesTest` and `VoiceScansTest` extended and green; a late final of a cancelled recognition starts nothing; nothing commits while the account `ActionHold` is held |
| **A-S3b** Screen prefetch | `ScreenPrefetch` (9.2) | `android/app/src/main/kotlin/dev/updraft/android/service/ScreenPrefetch.kt` (new), its wiring line in the service host, tests | prefetch dropped on lock, on a non-permitted app, on a credential screen and under R12; a run never uses a prefetch whose signature differs; no frame is ever requested by it |
| **A-S4** Tail with prelude (`full`) | `RunPrelude`; the tail run; `play` "not understood" path | `core/agent/Agent.kt`, `core/agent/Utterance.kt` (prelude type beside it), `core/prompt/Prompt.kt`, `android/app/src/full/**`, `android/app/src/play/**`, tests in `testFull`, `testPlay` | prompt golden updated on purpose; injection corpus green; `play` scan: no `RunPrelude` consumer that reaches a model session; cross-app tests green with a prelude present |
| **A-S5** Device pass (owner) | Checklist lines for 10.3; recorded traces (11.4) | `docs/DEVICE-TEST-CHECKLIST.md`, `shared/fixtures/voice/recorded/*` | the owner's numbers are written into section 10.3; `OPEN_HOLD_MS` and the default of the setting decided from them |
| **A-S6** Speculation (`full`, optional) | `Speculation`, `PrefetchedStream`, caps, consent switch and text | `android/app/src/full/**`, `core/provider/*` (a replaying `ModelStream`), `shared/data/native-locales/*.json`, `testFull` | `core.json` speculation cases; MockWebServer test: a discarded stream is cancelled and never parsed; scan: `Speculation` has no field or import that can act or speak; absent from `play` |

### 12.4 iOS

Nothing here can be run on this machine; every phase ends "compiles and passes on the Mac runner" and the controller phases are also behind the
owner's 9.7 go/no-go.

| Phase | Scope | Paths | Done when |
|---|---|---|---|
| **I-S1** Core port | `ClauseStream` in Swift beside the ported matcher | `ios/Packages/GateKit/Sources/GateKit/Stream/*`, `ios/Packages/GateKit/Tests/GateKitTests/StreamFixturesTests.swift`, `scripts/native/ios-sync-resources.mjs` | fixtures pass in `swift test` on the Mac runner; `scripts/native/ios-validate.mjs` green here |
| **I-S2** Controller | `DriveSession` gains a clause door for the allowlist the bridge supports; stop in last-clause position replaces the bare `StopWords` check; caption in the controller UI | `ios/Packages/ControllerKit/Sources/ControllerKit/Drive/*`, `ios/Packages/ControllerKit/Sources/ControllerKit/Voice/*`, `ios/ControllerApp/**`, tests in `ControllerKitTests` | session tests with `RecordingHands`: no bridge command from a partial outside the allowlist, none on a blocked screen, none while a confirmation is pending |
| **I-S3** Guide | Caption of the partial; `next` and `repeat` on a partial held 150 ms; `stop` on any partial (already) | `ios/Packages/GuideCore/Sources/GuideCore/Session/*`, `ios/App/**`, `GuideCoreTests` | existing session tests green; barge-in policy unchanged |

### 12.5 Optional, any time after A-S2: spoken tap by name

"tap wifi" with no model: a new instant kind `tap` that produces the existing native line `tap "wifi"` (spec 4.13: exactly one actionable row must
match or nothing happens), `Origin.USER`, **never before the final**, gated and confirmed as any tap. It makes the worked example of 10.3 fully local
and gives `play` a large gain. It needs tap words in 14 languages (native review) and golden cases; it is a grammar change, so it follows the
golden-parity process of spec 2.5. Paths: `js/instant.js`, `js/instant-grammar/*`, `shared/data/instant-grammar/*`, the three matchers, the goldens.

---

## 13. Risks and open points

| # | Risk | Position |
|---|---|---|
| K1 | Real recognisers revise more, or later, than the synthetic traces assume, so `open` runs for words the person did not say. | Tier B is the only new early kind; it has the longest hold; the revise rate is measured before the setting defaults on; the fallback is to drop tier B (one constant), which leaves exactly today's early kinds. |
| K2 | The connective, negation and correction lists for 13 languages were written without native review. A wrong `neg` list could let "don't go back" run `back`. | Streaming for a language stays off until its list is reviewed; English first. Missing words fail safe (one clause, today's path); a missing **negation** does not, which is why review is a gate and not a nicety. |
| K3 | A scroll that ran cannot be told from one the person wanted when the text is revised afterwards. | Accepted for reversible kinds only; shown in the caption; counted. |
| K4 | Speculation sends words to the provider that the final may not contain, including a sentence the person broke off on purpose. | Off by default, own consent, caps, `full` only; never for an utterance that is local so far; never inside the recogniser's own rhythm, on a sensitive app, with a frame, or after a wake-word start (9.1). Recommended: not built. |
| K5 | Continuous listening hears other people, a television, a video playing on the phone itself. | The starts and ends of listening are unchanged, and no new kind of command exists (R6). **What does change:** today an early command must be the whole utterance, so ambient talk rarely matches; with streaming, a command *inside* a longer overheard sentence can run ("... so go back and scroll down a bit ..." presses Back and scrolls). The damage is bounded by the allowlist (navigation and scrolling in permitted apps; with `earlyOpen`, opening a permitted non-sensitive app), by the gate, and by the fact that everything else still waits for a final and its confirmations. It is still more than before, it is one reason `earlyOpen` is off by default, and the device checklist of A-S5 includes "a video with speech playing next to the phone for 10 minutes: count what ran". This spec adds no speaker verification and does not claim to solve ambient speech. |
| K5b | Tier B contradicts driver.md 13 ("nothing that opens"). | Off by default; a marked amendment proposed in S1; owner decision O-B. |
| K6 | Tone or haptic disturbs the open recognition. | Tone off by default; device check. |
| K7 | `Agent` changes (deferred verdict, prelude) touch the most security-relevant class. | Two small, separately reviewed phases (A-S2 instant path only, A-S4 prelude); the existing review tests are run unchanged. |
| K8 | Three implementations drift. | One reference (JS) generates the expected events; exact-match fixtures; pinned skip counts. |
| K9 | The Swift side cannot be run here. | Stated in every iOS phase; the Mac runner task is a prerequisite. |

Open for the owner: **O-B**, whether `open` may run before the end of the sentence (tier B, an amendment of driver.md 13; default no); whether streaming defaults on after A-S5; whether to build A-S6 at all (recommended: no); who reviews each language's lists; whether 12.5 is wanted
before or after the device pass.
