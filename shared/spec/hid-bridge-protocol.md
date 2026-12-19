# HID bridge protocol, version 1 (normative)

Status: normative for the firmware (`firmware/hid-bridge/lib/proto`) and for every client (`BridgeKit` on iOS, and
any other transport that speaks it). Rationale and context: `docs/NATIVE-APPS-SPEC.md` sections 9 and 10.
Machine-checkable examples: `shared/spec/hid-bridge-vectors.json`. Where this text and the spec summary differ,
this text wins; every difference is listed in section 14.

Words MUST, MUST NOT, SHOULD are used as in RFC 2119. All multi-byte integers are little endian.

## 1. Transport

One GATT service. All characteristics require an encrypted, authenticated-by-LE-Secure-Connections link; the
board refuses legacy pairing and requires bonding. (The link itself is "just works"; section 9 explains why the
per-frame MAC is what authenticates the app, what the pairing code on the LED is for, and what "just works" leaves
open.)

| Name | UUID | Properties |
|---|---|---|
| Service | `377d6472-c6bf-4e23-b9e1-6000a77c16b9` | |
| `command` | `2adf854c-d166-420f-891a-8a78d42270b9` | write with response |
| `event` | `9261b75f-85e4-4b67-88d8-49c741c988d9` | notify |
| `info` | `d13941a0-eec3-41da-83b9-cac970067180` | read |

These UUIDs were generated once (random, version 4) in phase F1 and are pinned: they MUST NOT change. They are
also in `firmware/hid-bridge/lib/proto/proto_uuids.h` (with the little-endian byte arrays NimBLE wants) and in the
vectors file; a test compares all three.

A write to `command` carries exactly one frame. The ATT response to the write is the result: success means the
frame was authentic and accepted (section 6), an error means it was not. The error code in the response is the
`proto_err_t` number of section 7.

## 2. Frame

```
offset  size  field
0       1     ver      = 1
1       1     opcode
2       4     counter  (uint32)
6       n     payload  (n = length - 14, 0 to 166)
6+n     8     mac      = first 8 bytes of HMAC-SHA-256(key = pairing secret, message = bytes 0 .. 6+n-1)
```

* Total length 14 to 180 bytes. Shorter or longer frames are `E_LEN`; a version other than 1 is `E_VERSION`.
* The MAC is compared in constant time over all 8 bytes.
* HMAC-SHA-256 is RFC 2104 over SHA-256 (FIPS 180-4). The firmware's implementation is verified against RFC 4231 test
  cases 1 to 7 and against Python's `hmac` module (vectors file, `hmac_rfc4231`).
* Frames for `pair` and `pair_confirm` (section 9) are the only ones keyed by something other than the stored secret.

## 3. Session, counter, nonce

State kept per board: `secret` (32 bytes, one slot), `session` (bool), `last_counter`, a one-shot `nonce`.

1. When a central connects, and whenever a session ends, the board raises a local event; the glue draws 16
   random bytes from the hardware RNG, calls `proto_set_nonce` and notifies them as the `nonce` event (section 8).
   A nonce answers at most one `hello`. A notification can only be sent after the client has enabled notifications
   on `event`, so the board draws and notifies a fresh nonce again at that moment (when no session is running). A
   client therefore subscribes to `event` first and uses the **latest** `nonce` event for its `hello`.
2. `hello` payload is the 16-byte nonce. The `hello` counter MUST be
   `C0 = LE32( HMAC-SHA-256(secret, "UPDRAFT-CTR0" || nonce)[0..3] )` (the ASCII label has no terminator).
   The frame MAC then proves knowledge of the secret and freshness (the nonce is the board's challenge).
3. After an accepted `hello`: `last_counter = C0`, state `ARMED`, the nonce is consumed.
4. Every later frame MUST have `counter == last_counter + 1` (no window, no reordering: write-with-response keeps
   writes in order). An authentic in-order frame consumes its counter **even if the command is then refused** (a
   range or state error), so the app and board stay in step. A frame that fails authentication or ordering does not
   change `last_counter`.
5. The value `0xFFFFFFFF` is never used. A frame with that counter ends the session (state `IDLE`) and is refused with
   `E_COUNTER`; a `hello` whose `C0` is `0xFFFFFFFF` is refused the same way. The app starts a new session.
6. Outside a session only `hello` is accepted; any other opcode is `E_NOT_ARMED`.
7. `hello` inside a session is `E_SESSION`.

### Bad frames

A frame is **bad** (a "strike") when it fails before it is known to be authentic and in order:
`E_LEN`, `E_VERSION`, `E_NOSECRET`, `E_MAC`, `E_COUNTER`, `E_NONCE`, `E_NOT_ARMED`, and any refused `pair` or
`pair_confirm` frame. Three bad frames in a row drop the link: the board emits the local event `drop_link`, ends the
session (state `IDLE`, everything released) and the glue disconnects. Any accepted-in-order frame resets the count to
0. Authentic frames that are refused for content (`E_RANGE`, `E_HOLD`, `E_BUSY`, ...) are not strikes.

## 4. Opcodes

| Opcode | Name | Payload | Allowed in state |
|---|---|---|---|
| `0x01` | `hello` | nonce[16] | `IDLE` (no session) |
| `0x02` | `ping` | none | `ARMED`, `HOLD` |
| `0x10` | `move` | dx int16, dy int16, step u8, interval_ms u8 | `ARMED` |
| `0x11` | `button` | which u8, action u8, hold_ms u16 | `ARMED` |
| `0x12` | `wheel` | dy int8, dx int8 | `ARMED` |
| `0x13` | `key` | modifiers u8, usage u8, action u8 | `ARMED` |
| `0x14` | `text` | 1 to 64 ASCII bytes | `ARMED` |
| `0x15` | `consumer` | usage u16 | `ARMED` |
| `0x16` | `home` | none | `ARMED` |
| `0x20` | `hold` | none | `ARMED`, `HOLD` |
| `0x21` | `release` | none | `ARMED`, `HOLD` |
| `0x22` | `release_all` | none | `ARMED`, `HOLD` |
| `0x23` | `expect_confirm` | request_id u32, timeout_ms u16 | `ARMED`, `HOLD` |
| `0x30` | `pair` | secret[32] | `PAIRING` only (section 9) |
| `0x31` | `pair_confirm` | match u8 = 1, code u16; or match u8 = 0 alone | `PAIRING` only (section 9) |

Any other opcode in an authentic frame: `E_OPCODE`. In state `STOPPED` every authentic frame is `E_STOPPED`
(section 5). In `HOLD`, and in `ARMED` while a confirmation is pending (4.10), `move`, `button`, `wheel`, `key`, `text`,
`consumer` and `home` are `E_HOLD`.

A payload of the wrong length, or an enumeration value that is not defined below, is `E_PAYLOAD`; a number
outside a stated limit is `E_RANGE`. A command is validated completely before anything is queued: a refused command
sends no report at all.

### 4.1 `ping`
Heartbeat. At least every 500 ms while a run is active. Any accepted frame refreshes the heartbeat, `ping` is just the
cheapest one. 1,500 ms without an accepted frame in `ARMED` or `HOLD`: release everything, state `IDLE`, session ends.

### 4.2 `move`
`step` 0 means 10; `interval_ms` 0 means 8. `step` is at most 127; `interval_ms` at most 50. `dx` and `dy` are
not both 0, and `|dx| + |dy| <= 4000`. Let `m = max(|dx|, |dy|)` and `n = ceil(m / step)`. The move is `n` relative
mouse reports, one every `interval_ms`; report `i` (0-based) carries `trunc(d * (i+1) / n) - trunc(d * i / n)` for
each axis `d` (truncation toward zero), so the reports sum exactly to `(dx, dy)`, each is within one count of
`d / n`, and the longer axis never exceeds `step` per report. The command takes `n * interval_ms` ms and MUST NOT
exceed 3,000 ms (`E_RANGE` otherwise). With the defaults the longest accepted move is 3,750 counts on one axis.
Buttons held by an earlier `button down` stay in the mouse report (drag).

### 4.3 `button`
`which`: 1 left, 2 right, 3 middle. `action`: 1 down, 2 up, 3 click. `hold_ms` applies to `click` only (otherwise MUST
be 0, else `E_PAYLOAD`): at most 2,000 (`E_RANGE`), 0 means 20. `click` = down report, wait `hold_ms`, up report.
`down` leaves the button held until `up`, `release_all`, `hold`, stop, heartbeat timeout or link loss.

### 4.4 `wheel`
`dy` and `dx` are signed notches, each `|.| <= 30`, not both 0. One mouse report per notch (8 ms apart) carrying
+1 or -1 in the wheel and pan fields; `max(|dy|, |dx|)` reports. Values are passed to the HID wheel field unchanged
(positive = away from the user).

### 4.5 `key`
`modifiers` is the USB HID modifier bitmap (bit0 left Ctrl, bit1 left Shift, bit2 left Alt, bit3 left GUI,
bits 4 to 7 the right-hand ones). `usage` is a USB keyboard usage: `0x04..0x73` or `0xE0..0xE7`, else
`E_PAYLOAD`. `action`: 1 down, 2 up, 3 tap (down, 20 ms, up). One key at a time, no auto-repeat: a held key is one
report until `up`. If either Shift bit (`0x22`) is set and the build's profile is not marked as typing Shift
correctly (`allow_shift` false), `E_SHIFT`.

### 4.6 `text`
1 to 64 bytes (0 is `E_PAYLOAD`, more than 64 `E_RANGE`). Every byte MUST be a character with a key (section 12),
else `E_CHAR`. Characters that need Shift are `E_SHIFT` unless `allow_shift`. Each character is a key-down report
and a key-up report, 10 ms apart: `2 * len` reports, at most 1,280 ms. Nothing is typed if any character is refused.

### 4.7 `consumer`
`usage` MUST be one of: `0x00E9` volume up, `0x00EA` volume down, `0x00E2` mute, `0x00CD` play/pause, `0x00B5`
next track, `0x00B6` previous track, `0x0040` menu, `0x0223` AC Home; else `E_RANGE`. Sent as a press (20 ms) and a release.

### 4.8 `home`
The homing sequence of `docs/IPHONE-CONTROL-RESEARCH.md`: 25 mouse reports of `(-127, 0)` and then 25 of `(0, -127)`,
8 ms apart (about 400 ms). Horizontal first.

### 4.9 `hold`, `release`, `release_all`
`hold`: state `HOLD`; additionally releases everything and flushes the queue (the app sends it while a confirmation
is pending so the pointer cannot press the confirm control). `release`: `HOLD` to `ARMED` (no-op in `ARMED`).
`release_all`: all buttons and keys up, queue flushed, state unchanged. Idempotent.

### 4.10 `expect_confirm`
`timeout_ms` 1 to 24,000 (`E_RANGE`). While a request is pending a second one is `E_BUSY`. See section 5.

Because a pending request changes what the stop button does, the board limits it whatever the app sends:
* Accepting the request releases everything and flushes the queue (as `hold` does), and until the request is answered
  or times out every motion command is `E_HOLD`, in `ARMED` as well as in `HOLD`. So while the LED shows the white
  pulse nothing is moving and no key or button is down: the one press that does not stop cannot leave input running.
* For 2,000 ms after a press answered a request, a new `expect_confirm` is `E_BUSY`. A second press inside that
  time therefore always stops. **Two presses within 2 s stop the board in every state, whatever the app does.**

### 4.11 Limits enforced whatever the app sends
* Report queue: 64 reports ahead of the USB/BLE HID endpoint. Commands expand lazily into it.
* Command queue: 8 commands waiting or running; the 9th is `E_BUSY`.
* A command finishes or is dropped within 3,000 ms of its first report being sent. If the board is not polled in
  time (a stall), the command is dropped, everything is released and the `error` event carries `E_TIMEOUT`.
* The same happens when a queued report has been due for more than 3,000 ms and the output could not take it (USB
  not mounted or suspended, Bluetooth HID host not ready): everything queued is dropped and released, `E_TIMEOUT`.
  Input never plays long after it was commanded. The neutral reports of a release or a stop are exempt: they wait
  for the output as long as it takes.
* Every command ends with all buttons and keys released, except an explicit `down` (button or key), which the
  heartbeat window still covers.
* Profiles (section 11) refuse commands for devices they do not have: `E_PROFILE`.

## 5. State machine

States: `IDLE`(0), `ARMED`(1), `HOLD`(2), `STOPPED`(3), `PAIRING`(4). Initial state after a power cycle: `IDLE`.
After a reset that is not a power cycle (watchdog, panic, brown-out, software reset): `STOPPED` if the board was
`STOPPED` when it reset, otherwise `IDLE`. Never `ARMED`. Physical inputs: `press` (reported on the press-down edge), `double` (two presses), `long5` (held 5 s).

| From | Input | To | Effect |
|---|---|---|---|
| `IDLE` | accepted `hello` | `ARMED` | session starts, nonce consumed, `state` event |
| `ARMED` | `hold` | `HOLD` | release all, flush |
| `HOLD` | `release` | `ARMED` | |
| `ARMED`, `HOLD` | heartbeat timeout (1,500 ms) | `IDLE` | release all, session ends |
| `ARMED`, `HOLD` | link loss, or third bad frame | `IDLE` | release all, session ends |
| `IDLE`, `ARMED`, `HOLD`, `PAIRING` | `press` | `STOPPED` | release all and flush queue within the call; `stopped` and `state` events; pending confirmation, pairing candidate and pairing code dropped; from `PAIRING` also `secret_erase` (the board stays unpaired and a bond made in the window is erased) |
| `ARMED`, `HOLD` with a confirmation pending | `press` | unchanged | `confirm(request id)` event, pending cleared, **no stop**; no new request is accepted for 2,000 ms, so a second press stops |
| `STOPPED` | `press` | `STOPPED` | nothing |
| `STOPPED` | `double` | `IDLE` | the latch is released; the app still needs a new authenticated `hello` to arm |
| `IDLE`, `ARMED`, `HOLD` | `double` | `STOPPED` | a double press is two presses; the first stops |
| any except `PAIRING` | `long5` | `PAIRING` | release all; the stored secret and the bond are erased (one slot); 60 s window starts; a fresh random pairing code is drawn |
| `PAIRING` | `long5` | `PAIRING` | ignored |
| `PAIRING` | accepted `pair` | `PAIRING` | candidate kept, the code is shown on the LED; the 60 s start again, once per window |
| `PAIRING` | window elapsed | `IDLE` | candidate and code discarded; the board is unpaired; `secret_erase` (a bond made in the window is erased) |
| `PAIRING` | `pair_confirm` with the right code | `IDLE` | secret committed |
| `PAIRING` | `pair_confirm` with a wrong code, or match 0 | `IDLE` | candidate discarded, `secret_erase`: unpaired, bond erased, link dropped |
| any | link up/down in `STOPPED` | `STOPPED` | `STOPPED` is not left by any link event |

**The stop latch.** `STOPPED` is left only by the two physical gestures above (`double` to `IDLE`, `long5` to
`PAIRING`). No frame of any opcode, no reconnect, no timer and no reset leaves it; an authentic
frame in `STOPPED` is refused with `E_STOPPED` before its counter or payload is looked at. The board keeps a mark in
memory that survives every reset except loss of power and starts `STOPPED` again when it finds it, so nothing that
makes the board restart (a fault, the watchdog, a brown-out) releases the latch. Unplugging the board is a physical
act by the user: a power cycle starts in `IDLE`, never `ARMED`. This is tested exhaustively over all 256 opcodes.

**LED** (always shows the state): `IDLE` off; `ARMED` slow green; `HOLD` amber; `STOPPED` solid red; `PAIRING`
blue pattern; a pending confirmation in `ARMED` or `HOLD` shows the white pulse instead.

**Stop latency.** The call that handles `press` releases everything synchronously: three neutral reports (mouse,
keyboard, consumer) are queued as *urgent* (sent without waiting for pacing) and the paced queue is dropped. The glue
sends them first. The 100 ms budget of H3 is then the glue's scheduling latency; the stop-button ISR MUST only set a
flag that the main task handles at once.

**Confirmation.** `expect_confirm(id, t)` lights the white pulse, releases everything and freezes motion commands
(4.10). A single `press` before `t` ms sends `confirm(id)` and does not stop. After the timeout the board emits
`confirm_timeout`, and a press stops again. Without a pending request a press always stops, and no request can be
pending in the 2,000 ms after a press answered one. The app can therefore never turn the stop button off: at any
moment either a press stops, or nothing is moving and the next press within 2 s stops (H2).

## 6. Results

`proto_rx` returns `OK` or an error. The glue maps `OK` to ATT success and any error to an ATT error carrying the
code. Authentic frames refused for content additionally emit the `error` event.

The ATT error code of a refused write is `0x80 + code` (code from section 7, so `E_MAC` is `0x84`), because
`0x80` to `0x9F` is the range the ATT protocol reserves for application errors and the bare numbers 1 to 19 would
collide with standard ATT errors (`1` is "invalid handle"). Standard ATT errors mean something else: `0x05`, `0x08`
and `0x0F` (insufficient authentication, authorization, encryption) mean the link is not paired or not encrypted.
A write longer than 181 bytes is cut at 181 by the board and is `E_LEN`. A client needs an ATT MTU of at least 183
to write a 180-byte frame (iOS negotiates 185).

## 7. Error codes

`0 OK`, `1 E_LEN`, `2 E_VERSION`, `3 E_NOSECRET`, `4 E_MAC`, `5 E_COUNTER`, `6 E_NONCE`, `7 E_NOT_ARMED`,
`8 E_OPCODE`, `9 E_PAYLOAD`, `10 E_RANGE`, `11 E_HOLD`, `12 E_STOPPED`, `13 E_BUSY`, `14 E_SHIFT`, `15 E_CHAR`,
`16 E_PROFILE`, `17 E_SESSION`, `18 E_PAIRING`, `19 E_TIMEOUT` (event only).

## 8. Events (`event` characteristic, notify)

`ver(1) | code(1) | data`. Events are **not authenticated**: they come from the board over the encrypted link and are
informational. A client MUST NOT grant anything because of an event except as a fail-safe (a `stopped` event stops
the run); it MUST NOT accept an event as proof of the user's consent for a payment or credential action without also
holding the matching `confirm` request id it issued.

| Code | Name | Data |
|---|---|---|
| `0x01` | `state` | state u8 (sent on every change, and as the reply to `hello`) |
| `0x02` | `stopped` | none (the button was pressed) |
| `0x03` | `confirm` | request_id u32 |
| `0x04` | `queue_empty` | none (once, after the last queued report was sent) |
| `0x05` | `error` | code u8 (an authentic frame was refused, or `E_TIMEOUT`) |
| `0x06` | `nonce` | nonce[16] (challenge for the next `hello`) |
| `0x07` | `confirm_timeout` | none |

Board-local events (never sent): `drop_link`, `secret_commit`, `secret_erase`, `pair_rng_needed`,
`pair_code(0..9999)`. The pairing code goes to the LED and nowhere else: it is never notified and never logged. The core keeps
the 16 newest events; on overflow the oldest is dropped (the state is always readable from `info`).

## 9. Pairing and bonding

1. A new pairing is accepted only in the `PAIRING` state, entered by holding the board's button 5 s and lasting 60 s.
   Entering it erases the stored secret and the bond: one slot. The board draws a **pairing code**, a uniformly random
   number from 0000 to 9999 from its hardware random generator (never derived from anything a client sent). Without a
   code (random generator failure) no `pair` frame is accepted.
2. In the window the app writes `pair`: counter 0, payload the 32 random secret bytes, MAC keyed **by that secret**
   (this guards against corruption only; the link is the confidentiality). An all-zero secret is `E_PAYLOAD`. The first
   `pair` frame wins; a second is `E_PAIRING` until the window ends. A disconnect discards the candidate. The first
   accepted `pair` of a window starts the 60 s again (once), so there is time to read the code.
3. The board blinks the pairing code on its LED: white blinks (200 ms on, 250 ms off), one group per digit, thousands
   first; a digit 1 to 9 is that many blinks, a digit 0 is one long blink (800 ms); 1.5 s pause between digits, 3 s
   pause before the code repeats, until the window ends or the state changes. 4207 is four blinks, two blinks, one
   long blink, seven blinks. The user reads the four digits and types them into the app.
4. The app writes `pair_confirm`: counter 1, MAC keyed by the candidate, payload `01` followed by the code as u16
   (three bytes). The board compares the code in constant time. The right code commits the secret to encrypted NVS
   (local event `secret_commit`) and returns to `IDLE`. A wrong code is `E_PAIRING`, erases everything (local event
   `secret_erase`: secret, bond, link) and returns to `IDLE`, unpaired: **one guess per button hold**. The one-byte
   payload `00` is the app's cancel and does the same without an error. Any other payload is `E_PAYLOAD` and changes
   nothing.
5. A timeout, or a press of the button in the window, discards candidate and code, leaves the board unpaired and
   erases the bond of whoever paired the link in that window (`secret_erase`). The board never keeps a bond without
   a secret: it also erases all bonds when it starts unpaired.
6. Why a secret on top of a bond: an iOS bond belongs to the phone, not to the app; any app with Bluetooth permission
   can write an encrypted characteristic. The MAC is what binds the board to Updraft.
7. Why the code. Whoever writes `pair` first chooses the secret, and that can be someone other than the owner's
   Updraft: another app on the same iPhone (it shares the bond), or a radio nearby that bonded in the open window
   (the link pairing is "just works", so anyone in range can). Such a writer can key `pair_confirm` too, because the
   candidate is its own. The code is the one thing it cannot know: it exists only as light on the board. With a
   uniformly random four-digit code and one guess per window, a writer that cannot see the LED commits its secret with
   probability 1 in 10,000 per button hold, however the user behaves. An app MUST ask for the code only after its own
   `pair` was accepted; if `pair` is refused with `E_PAIRING` someone else was first, and the app says so and tells the
   user to hold the button again.
8. What this does not cover (accepted for version 1, owner decision pending). "Just works" link pairing has no
   protection against an **active** man in the middle who relays the link pairing during the window: it would read the
   secret in `pair` and relay the code. A passive listener learns nothing (LE Secure Connections key agreement). Closing
   the active case needs an authenticated link pairing (LE Secure Connections passkey entry with the board as display,
   six digits on the LED, or a board with a real display) and then the *authenticated* permission flags of decision
   14. Until then: pair in a place where nobody can be running a radio relay next to you.

## 10. `info` characteristic (read)

14 bytes: `ver(1)=1`, firmware major, minor, patch (3), profile (1), state (1), build hash (8 bytes). The app refuses
a board whose `ver` it does not know. The `profile` byte is a number from section 11; a client that does not know a
number MUST treat the board as having no usable output rather than guess. The build hash is the first 8 bytes of the
SHA-256 of the firmware's ELF file, stamped into the image by the build (ESP-IDF application descriptor); a build
that was not stamped reports a hash derived from its version and build time instead, so the field is never all zero.
`firmware/hid-bridge/tools/build_hash.py` prints the same 8 bytes from a built `firmware.bin`.

## 11. Profiles

| # | Name | Output | Devices |
|---|---|---|---|
| 0 | `composite` | USB HID | mouse, keyboard, consumer |
| 1 | `keyboard_only` | USB HID | keyboard, consumer |
| 2 | `pointer_only` | USB HID | mouse |
| 3 | `ble_hid` | Bluetooth HID over GATT | mouse, keyboard, consumer |
| 4 | `ble_keyboard_only` | Bluetooth HID over GATT | keyboard, consumer |
| 5 | `ble_pointer_only` | Bluetooth HID over GATT | mouse |

Chosen at power-on (a button gesture, stored in the board's non-volatile memory) or fixed by a build flag, never by
a command. `allow_shift` is a build property, set only after the typing test (spec 9.7 item 1) shows Shift works.
`keyboard_only` and `ble_keyboard_only` refuse `move`, `button`, `wheel`, `home`; `pointer_only` and `ble_pointer_only`
refuse `key`, `text`, `consumer` (`E_PROFILE`).

**BLE HID profiles (3 to 5).** The board is a Bluetooth keyboard and mouse to the phone and the Updraft app's command
peripheral on the *same* connection: one GATT table holds the HID service (UUID `0x1812`, with Device Information and
Battery) and the command service of section 1. There is one bond, one pairing window and one encryption key for both;
the command service is unchanged and everything in sections 1 to 9 applies as written. In these profiles the board
exposes **no USB HID device**. The HID service is the same report map as the USB profile with the same devices (3 =
0, 4 = 1, 5 = 2: byte for byte), with one Report characteristic per input report (Report Reference id and type
`input`), plus the keyboard LED output report; every characteristic requires an encrypted link with a 16-byte key.
Reports are sent as notifications only while the link is encrypted and bonded and the host has enabled notifications of
every input report of the profile; until then they stay queued in the core, for at most 3,000 ms (4.11), and when the link drops
the host releases all keys and buttons by itself.

Safety semantics are the USB ones, unchanged: the stop button, the heartbeat timeout and link loss produce the same
neutral reports (all zero, one per device of the profile) through the same path; the independent stall failsafe sends
neutral reports directly and discards anything queued. The latch, the 100 ms budget of the stop gesture and the state
machine do not depend on the output.

The advertisement of a BLE profile carries the HID service UUID and a GAP appearance (`0x03C0` generic HID for 3,
`0x03C1` keyboard for 4, `0x03C2` mouse for 5) next to the command service UUID; the name is `Updraft HID` (3),
`Updraft Keys` (4) or `Updraft Mouse` (5) so two boards can be told apart.

A change of profile between a USB profile and a BLE one, or between two BLE ones, changes what the phone has bonded
(its cached GATT table). The board therefore erases the pairing secret and the bond when it starts with a different
profile than it last ran in such a case (not for USB to USB), and the owner pairs again. The USB profiles 0 to 2 keep
their bond across changes among themselves.

## 12. Key map (text command)

Without Shift: `a`-`z` (`0x04`-`0x1D`), `1`-`9` (`0x1E`-`0x26`), `0` (`0x27`), newline (`0x28` Enter), tab (`0x2B`),
space (`0x2C`), `- = [ ] \ ; ' \` , . /` (`0x2D 0x2E 0x2F 0x30 0x31 0x33 0x34 0x35 0x36 0x37 0x38`).
With Shift (only if `allow_shift`): `A`-`Z`, `! @ # $ % ^ & * (` `)`, `_ + { } | : " ~ < > ?` with the usage of
the unshifted key and the left-Shift bit. 97 characters in all (50 plus 47). Everything else is `E_CHAR`.

## 13. Reports produced

Mouse: buttons (bit0 left, bit1 right, bit2 middle), dx, dy, wheel, pan (int8 each). Keyboard: modifiers and one
key usage. Consumer: one 16-bit usage. The descriptors themselves are firmware (phase F2). Neutral = all zero.

## 14. Differences from the summary in docs/NATIVE-APPS-SPEC.md 10.3

These are decisions the summary left open, made in phase F1; the summary should be updated to match.
1. `hello` payload is the nonce itself; the frame MAC is the "HMAC over it". `C0` derivation and the label are fixed.
2. `pair` and `pair_confirm` opcodes and the exact pairing flow (the summary described it in prose; changed again by decision 22).
3. The report queue (64) is a look-ahead ring; commands expand lazily, so a 64-character `text` (128 reports) is accepted.
   Commands queued behind the running one: 8.
4. `|dx| + |dy| <= 4000` is the meaning of "4,000 counts", and a move must also fit 3,000 ms.
5. `hold` also releases everything and flushes the queue.
6. In `STOPPED`, `long5` goes to `PAIRING` (the only way to start a pairing, because a press always stops first) and
   leaving pairing yields `IDLE`; the summary only named the double press.
7. The last counter value `0xFFFFFFFF` is never used.
8. Events are unauthenticated (section 8); the summary did not say.
9. `consumer` is an allow-list of eight usages, not "volume, play/pause and similar".
10. Heartbeat: any accepted frame counts, not only `ping`.
11. Unknown authentic opcodes are refused without a strike; unauthenticated garbage is a strike.

Decisions made in phase F2 (board glue), also reflected in the summary:
12. The ATT error of a refused write is `0x80 + code` (section 6).
13. A fresh `nonce` is notified when the client enables notifications on `event` (section 3).
14. The `command`, `info` characteristics carry the *encrypted* permission flags with a 16-byte minimum key; the
    *authenticated* (MITM) flag is not used, because with "just works" association the key is by definition not
    authenticated and the flag would refuse every client. The per-frame MAC authenticates the app. The board also
    refuses a link that is not encrypted with a full-size key and bonded, whatever the flags say.
15. Legacy pairing is not compiled in; LE Secure Connections only. A new link pairing is accepted only in the `PAIRING`
    window; a stranger who completes pairing outside it is disconnected and its bond is deleted when the link drops
    (the Bluetooth stack stores the keys only after the board's refusal, so the refusal alone would leave a bond).
    One bond slot: starting a pairing erases the bond with the secret; a refused, cancelled or timed-out pairing
    erases it again; inside the window a newer link pairing replaces an older one.
16. The blink code for the digit 0 is a long blink (section 9).
17. The `info` build hash is the first 8 bytes of the firmware image's SHA-256 (the ESP-IDF application descriptor).

Decisions made in phase F3 (BLE HID and profiles):
18. Profiles 4 and 5 (`ble_keyboard_only`, `ble_pointer_only`) were added next to 3 so a keyboard-only Bluetooth device
    exists for the iPhone Shift problem (research: a composite accessory with a mouse role loses Shift on iOS; a
    keyboard-only one types correctly). The research found that two HID services in one device did not fix it, so the
    separate-profile option is two separate devices: one board in profile 4 and one in 5, or one board in profile 4 and a
    USB board in profile 2.
19. In the BLE profiles one connection is the HID link and the command link (section 11); one bond slot serves both.
20. The profile is chosen at power-on by a button gesture and stored; a change that touches Bluetooth erases secret and
    bond (section 11). The build flag `BRIDGE_PROFILE` is the default of a board that never had a choice stored.
21. The `info` build hash falls back to a derived value when the image is not stamped, so it is never blank (section 10).

Decisions made in the security review of F1 to F3 (they change version 1 before any client shipped; the vectors
file carries the new frames):
22. The two-digit check value derived from the secret is gone (label `UPDRAFT-CHECK` is no longer used). It did not
    authenticate anything: the party that wrote `pair` could compute it and could send `pair_confirm` itself. It is
    replaced by the board-random four-digit pairing code that the user types into the app (section 9, items 1 to 4
    and 7). `pair_confirm` carries the code; a wrong code ends the window.
23. An accepted `pair` restarts the 60 s window once; an all-zero secret is refused.
24. A pairing window that ends without a commit (timeout, stop press, wrong code, cancel) erases the bond made in it.
25. `expect_confirm` releases everything and freezes motion commands while it is pending, and cannot be issued again
    for 2,000 ms after a press answered one (4.10, section 5): the app cannot neutralise the stop button.
26. Reports that could not be handed to the output for 3,000 ms are dropped (4.11).
27. The stop latch survives a reset that is not a power cycle (section 5).
28. Known and left open: an active man in the middle during the pairing window (section 9, item 8); frames are not
    bound to a session by their MAC, only by the counter, whose start is derived from the nonce (a replay needs the
    link key and a counter collision; binding the MAC to a per-session key is the fix if the link key is ever
    considered exposed).

## 15. Conformance map

Every row of 10.3 and every transition of 10.5 is covered by a named host test (`firmware/hid-bridge/test/`):

| Requirement | Tests |
|---|---|
| frame, MAC, limits of 180 bytes | `test_codec.c`: reference frames, bit-flip, length bounds |
| `hello`, nonce, `C0` | `test_session.c`: `test_hello_*`, `test_first_counter_is_fixed_by_the_challenge`, `test_a_nonce_answers_only_once` |
| counter, replay, strikes | `test_session.c`: `test_counter_*`, `test_a_replayed_*`, `test_three_bad_frames_*` |
| `ping`, heartbeat | `test_state.c`: `test_heartbeat_*`; `test_session.c`: `test_ping_before_hello_is_refused` |
| `move`, splitter, limits | `test_splitter.c` |
| `button`, `key`, `text`, `consumer` | `test_commands.c` |
| `wheel`, `home` | `test_splitter.c` |
| `hold`, `release`, `release_all` | `test_commands.c`: `test_hold_*`, `test_release_all_*` |
| `expect_confirm`, `confirm` | `test_commands.c`: `test_expect_confirm_*`; `test_state.c`: confirmation tests |
| queue, deadline, ends released | `test_commands.c`: limits group |
| every state transition, LED | `test_state.c` |
| pairing | `test_state.c`: pairing group; `test_security.c`: pairing code (one guess, all 10,000 codes, random draw, window) |
| stop button cannot be neutralised by `expect_confirm`; stale reports dropped; no bond without a secret; latch across a reset; random traffic under the sanitizers | `test_security.c` |
| stop latch (exhaustive over opcodes) | `test_latch.c` |
| BLE HID profiles: devices, report map, GATT layout, readiness, neutral reports on stop and heartbeat, selection window, stored profile, build hash | `test_glue_profile.c` |
