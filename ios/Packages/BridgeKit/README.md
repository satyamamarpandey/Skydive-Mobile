# BridgeKit

The iPhone controller's client for the HID bridge board (docs/NATIVE-APPS-SPEC.md 12.4, phase I12; protocol: `shared/spec/hid-bridge-protocol.md`, normative).

**Status: written but not finished. Completion waits for the owner's 9.7 hardware go/no-go.** Pure Swift, no CoreBluetooth, no Security framework, no CryptoKit on Linux. Not linked by the guide app: only the test bundle links it (`scripts/native/ios-validate.mjs`, check 6). The app-side layer (CoreBluetooth central, Keychain store, controller object, board screen) is in `ios/Controller/Bridge/`.

| Folder | What |
|---|---|
| `Crypto/` | `SHA256Digest` (FIPS 180-4, written for this repository, no third-party code), `HMACSHA256Provider` and `PureHMACSHA256` (RFC 2104), `CryptoKitHMACSHA256` (`#if canImport(CryptoKit)`, what the app uses), `constantTimeEqual` |
| `Wire/` | constants and UUIDs, `ProtoError` (codes, strikes, ATT mapping `0x80 + code`), `BoardInfo`, `BoardEvent`, `FrameCodec` (the only place a frame is built), `BridgeCommand` (validated payloads), `KeyMap`, `MoveMath`, `Homing` |
| `Session/` | `BridgeSession`: hello, `C0`, strict +1 counters, MAC, strikes, heartbeat, hold, confirmation, stop, with no I/O |
| `Pairing/` | `PairingFlow` (`pair`, the code, `pair_confirm`, cancel), `BoardSecretStore`, `SecureRandomSource` |
| `Selection/` | `BoardSelection`: which peripheral is the board. Pairing collects candidates (`BoardCandidate`: advertised name, `SignalBucket`, last 4 hex of the identifier) for a 5 s window and never picks one; only the tapped one is connected. After pairing the identifier is saved through `BoardIdentityStore` (private Keychain group, next to the secret) and only it is connected; others advertising the same UUID are ignored. `forget()` clears it |
| `Link/` | `BridgeTransport` (the CoreBluetooth seam), `BridgeLink` (reconnect state machine, subscribes first, reads info, arms) |

## What the tests establish (134 on Linux, Swift 6.1.2)

* T10: `shared/spec/hid-bridge-vectors.json` passes: UUIDs, `C0`, every frame byte for byte, bad frames, the pairing frames, the move splits, all 97 key-map characters, homing, RFC 4231.
* A frame with a wrong MAC or counter is never produced: `FrameCodec.encode` is the only way out and refuses a bad key, an oversized payload and the counter `0xFFFFFFFF`; the session derives the counter and the MAC in one step and advances it only on the board's answer. 60 randomised runs of the whole client (commands, radio loss, stops, releases, forced refusals and strikes) against a fake board that checks every MAC and counter itself saw no MAC, counter, nonce, length, version, secret or not-armed failure, and never two bad frames in a row. The mutation "counter + 2" fails 417 assertions.
* A wrong frame is never accepted: 600 tampered, truncated, extended, replayed, skipped and cross-keyed frames are refused by the board model and leave its counter unchanged. (The board model is a Swift re-statement of `proto_core.c`'s rules; the firmware's own C tests and the shared vectors cover the C side. A frame encoded by C and decoded by Swift, and the other way round, is what the vectors file is.)
* Heartbeat: a ping after 400 ms of silence (the spec's limit is 500 ms, the board's timeout 1,500 ms); no gap over 500 ms in 30 simulated seconds; none after a stop.
* Reconnect: backoff 0, 0.25, 0.5, 1, 2, then 5 s; restarted after an armed session; no retry loop on a rejected secret; a stop survives link loss and is never undone by the client.

## Decisions

* One write is outstanding at a time. Write with response keeps order, and then an error says exactly which counter was refused. A pipeline would let one strike cascade into three.
* After a strike the link is dropped and rebuilt rather than patched: the client never sends a second bad frame in a row.
* A `stopped` event, or a `state` event of IDLE, PAIRING, STOPPED or HOLD, only downgrades; an `armed` event never arms; a `confirm` counts only for the request id this client issued.
* After a stop nothing is sent (not even a heartbeat) until `rearm()`; the board's double press alone does not arm anything.
* The pairing code prompt exists only in the phase `awaitingCode`, after the board accepted this client's own `pair`. Before `pair`, `info` must say PAIRING. The secret goes to the Keychain just before `pair_confirm` leaves and is removed when the board says no; when the link dies during `pair_confirm` it is kept (the board may have committed).
* After a successful pairing the link reconnects normally (the commit also notifies a nonce, so staying on the link would work; reconnecting keeps one path).
* A restored CoreBluetooth connection is cancelled and remade: the board's session belongs to the app instance that said hello.
* Board identity (protocol 9 item 8, no protocol change): the first peripheral advertising the service is never trusted. Pairing shows a list (name, signal bucket, last 4 hex of the identifier), refuses to auto-pick even a single candidate, and connects only to the tapped one; the identifier is remembered when the secret is saved (`confirming`) and dropped if pairing fails without a saved secret; afterwards `connect` uses only that identifier and a restored connection to any other peripheral is ignored. Forgetting the board deletes secret and identity. An identifier an older build kept in UserDefaults is migrated once. 21 tests in `SelectionTests`. This narrows the relay/impostor risk; it does not remove it (a nearby attacker can still be tapped by mistake, and the four-digit code on the board remains the proof).
* The pairing secret is in a private Keychain group only (see `ios/VERIFY-ON-MAC.md`, item 3 of the BridgeKit section).

## Questions for the protocol text (nothing was changed; shared/spec is not ours to edit)

1. `E_PAIRING` on `pair` means both "outside the pairing window" and "someone else was first" (`proto.h`); section 9 item 7 gives only the second reading. The client tells them apart by reading `info` (state PAIRING) before it writes `pair`.
2. Section 3 says a fresh nonce follows a session end but not in what order relative to the `state` event. The firmware pushes the nonce first, then `state(IDLE)` (`lose_session`), and `state(IDLE)` first, then the nonce, for the double press out of STOPPED. The client accepts either order.
3. Section 4.1 says the heartbeat is needed "while a run is active", but the 1,500 ms timeout applies to every `ARMED`/`HOLD` session. The client pings whenever armed.
4. After `pair_confirm` commits, the text does not say whether the link stays usable (the firmware notifies a nonce and returns to IDLE, so it does).
5. The `info` state can be stale by the time the client acts on it (a state change between the read and the hello); a hello refused for that reason is `E_SESSION`, `E_STOPPED` or a strike, and the client rebuilds the link.

```sh
swift test      # inside ios/Packages/BridgeKit, in a full checkout (the tests read shared/spec/hid-bridge-vectors.json)
```
