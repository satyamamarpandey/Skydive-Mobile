# AccountKit

The optional sign-in of Updraft on iOS (docs/ACCOUNTS-SPEC.md section 11, phases IA1 to IA4). Foundation only: no Firebase SDK, no
`AuthenticationServices`, no Security framework. Everything platform-specific is injected through five protocols (`AuthTransport`, `TokenStore`,
`AccountKeyValue`, `RandomSource`, `AccountClock`), so the whole of it runs on Linux against the fixtures in `shared/fixtures/accounts`.

| File | What it is |
|---|---|
| `AccountConfig` | The five Info.plist keys, validated; nil (no accounts) unless complete and well formed; Google without Apple is nil too (4.8) |
| `AuthTransport`, `AuthAPI` | The REST client of 2.2 over three fixed hosts; no state, no logging, no server text escapes |
| `JWT`, `TokenValidator` | The 4.3 checks (no signature check on the phone, on purpose) |
| `AccountRules`, `AttemptLimiter` | 3.10 and 3.12 |
| `GoogleAuthRequest`, `AppleAuthRequest`, `PKCE`, `SHA256` | The iOS credential steps of 11.2 and 11.3 as pure code |
| `AuthLatch` | Section 5: held while an account screen is composed or a credential request is in flight, plus 2 s |
| `AccountSession` | The state machine of 3: sign-up, pending, sign-in, reset, refresh, link, unlink, delete, the existing-account notice, the wall |
| `AccountStrings` | The English text of the screens (one sentence per `AuthError`) |

Rules that stay true (each has a test): nothing here imports GuideCore, GateKit, ControllerKit or BridgeKit and none of them imports this (AC1); no token, code,
nonce or password is printed, logged, stored outside the sealed record or put in a URL (AC6); a sign-in result is accepted only while the latch is held and only for a
request this app instance started less than 10 minutes ago (AC7); re-authentication of the same account within 5 minutes in the same foreground session is
needed to change a password, link, unlink or delete (AC9). `Resources/common-passwords.json` is copied from `shared/data` by `scripts/native/ios-sync-resources.mjs`.
