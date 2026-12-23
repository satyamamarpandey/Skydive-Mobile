# Updraft accounts: sign-up and sign-in through the owner's Google project (implementation spec)

Status: design, 2026-12-23. Nothing in this document is built yet. It extends `docs/ARCHITECTURE.md` (web) and
`docs/NATIVE-APPS-SPEC.md` (Android, iOS) and changes four of their statements on purpose (section 15 lists the exact edits).

How to read it: sections 1 to 8 are rules every platform follows; 9 to 11 are per platform; 12 is the owner's console work;
13 is the test plan; 14 is the build plan, one phase per coding agent. **(owner)** marks a step only the owner can do.
**(unverified)** marks a claim that could not be checked from this sandbox (no Google project, no phone, no Mac) and names
the check that settles it.

Reviewed 2026-12-23 by an independent security pass. It re-fetched [R3], [R7], [R8], [R14], [R15] and [R22] and found the
statements taken from them accurate; it added AC12, rows A2 and G of 3.6, T23, the UI-only reading of the wall (7.1), the
web boot file (9.1), smaller phases and section 14.1. Nothing was built or run for the review either.

No design makes an app impossible to break into. This one keeps the damage of a stolen or forged account at "somebody can
see an email address and delete an account record", because an account is never an input to anything that controls a phone.

---

## 0. Decisions at a glance

| # | Decision | Why (short) |
|---|---|---|
| K1 | **Firebase Authentication (Identity Platform) in the owner's Google Cloud project, called over REST only**: `identitytoolkit.googleapis.com` and `securetoken.googleapis.com`. No Firebase SDK on any platform. Updraft still runs no server | Confirmed: every flow needed has a documented REST method [R1][R2]. Keeps N17 (no Firebase dependency) and the web CSP |
| K2 | **An account is identity only.** There is no sync, no backup, no entitlement. The UI says so. An account state is never read by the gate, the permission model, the Actor or a driver | Hard rule (a). Section 1 |
| K3 | **Optional by default.** Onboarding offers "Continue without an account". Owner build flag `requireSignIn` (default false) | App Review 5.1.1(v) [R12]. Section 7 |
| K4 | **Absent by default.** Project id, API keys and client ids come from one git-ignored file, `config/accounts.json`. Without it no account code path is reachable, no account UI exists and nothing contacts Google (tested per platform) | Hard rule (d). Section 6 |
| K5 | Sign-in methods: **email + password** (all platforms), **Google** (all platforms), **Sign in with Apple** (iOS only, and mandatory there whenever Google is offered) | Guideline 4.8 [R12]. Section 11.3 |
| K6 | **Web Google sign-in: full-page redirect, authorization-code flow brokered by Identity Toolkit** (`accounts:createAuthUri` then `accounts:signInWithIdp` with a `sessionId`). No Google script, no popup, no token in a URL | Google's token endpoint has no secretless client authentication for web clients (`client_secret_post`/`client_secret_basic` only [R5]) and Google calls the direct implicit flow legacy and insecure [R6]. Firebase holds the web client's secret; the browser only ever carries a one-time code bound to our `sessionId`. Section 9.3. **(unverified end to end)**: phase W0 is the gate |
| K7 | **Android Google sign-in: Credential Manager** (`androidx.credentials` 1.6.0, `credentials-play-services-auth` 1.6.0, `googleid` 1.2.1). **A narrow, documented exception to N17**, compiled only into builds whose config asks for Google sign-in | Google no longer supports custom URI schemes for Android OAuth clients [R3][R4], and loopback redirects are deprecated on mobile [R3], so "code + PKCE in a Custom Tab" has no supported redirect. The default build keeps N17 intact. Section 10.4 |
| K8 | **iOS Google sign-in: `ASWebAuthenticationSession` (ephemeral) + authorization code + PKCE (S256)** with the iOS client's reversed client id as callback scheme. No SDK, no URL scheme in `Info.plist` | iOS clients need no secret [R3]; Google's own iOS guide configures the reversed-client-id scheme [R7]. Section 11.2 |
| K9 | **Tokens**: the refresh token is sealed in a second vault per platform (Keystore, Keychain, web vault) with its own key and AAD. The ID token lives in memory only. Neither is logged, exported, put in a URL or shown | Hard rule (e). Section 4 |
| K10 | **Agent isolation**: an `AuthLatch` blocks every action while any sign-in or account surface is open, a sign-in result is accepted only while the latch is held, and the system surfaces involved are protected surfaces | Hard rule (f). Section 5 |
| K11 | **Second factor: TOTP only, optional, last phase**, and only if the owner upgrades the project to Identity Platform. Never SMS. Clients built before that phase handle "this account needs a second step" by refusing politely | REST exists (`v2/accounts/mfaEnrollment`, `v2/accounts/mfaSignIn`) [R2][R10]. Section 3.8 |
| K12 | **App Check: not used in v1** and must stay *unenforced* for Authentication | Only iOS could mint a token without an SDK (App Attest over REST [R11]); Android needs the Play Integrity library and fails on sideloaded `full`; web needs Google's reCAPTCHA script, which the CSP forbids. Enforcing would lock out two platforms. Section 3.11 |
| K13 | **Email action links** (verify address, reset password) open Firebase's hosted page for the project. The apps never receive an out-of-band code, so no deep link and no URL scheme is added for them | Keeps "no deep links" (NATIVE-APPS-SPEC 3.3) |
| K14 | **Account deletion in every client**, always behind a fresh re-authentication, plus the web app as the deletion link Google Play requires | Play policy [R13], 5.1.1(v) [R12]. Section 3.7 |

---

## 1. What an account is for today, and what it is not

Say this in the UI, the store listings and the review notes, in these words or closer ones:

> An Updraft account only identifies you: it stores your email address with the developer's sign-in service (Google
> Firebase). It does not sync, back up or unlock anything. Your API keys, permissions, workflows, activity log, screen
> content and speech stay on this device exactly as before.

What it gives today: a "Signed in as" line, account management (verify, reset, link, delete), and for the owner a list of
who signed up. With `requireSignIn` the owner can ask people to sign in once before first use; that is a courtesy gate in
client code, **not a security boundary** (there is no server to enforce it). It exists so a later opt-in feature (sync,
support, licences) has an identity to attach to; any such feature needs its own spec and section 8's rule T-FUTURE.

### Invariants (new; `AC` prefix; each has a named test in section 13)

- **AC1.** Account state is never an input to the gate, the device gate, permissions, ask-before levels, confirmations, the Actor, `Hands`, workflows, routines or the kill switch. Signing in or out changes none of them. Enforced by a source scan: those modules do not import the account modules (lists in 9.1, 10.1, 11.1). Two things look like exceptions and are not: (1) the Actor and the run entry points read `ActionHold` (section 5), a yes/no "an account screen is open" that carries no account state and can only refuse; (2) the `requireSignIn` wall (7.1) is a screen in the UI layer, it is not read by any of the modules named here.
- **AC2.** Nothing leaves the device because of an account except: the email address and password the person typed (to Identity Toolkit), Google's or Apple's sign-in response (to Identity Toolkit), the account's own tokens (to Identity Toolkit and Secure Token) and, on iOS, the authorization code and PKCE verifier (to Google's token endpoint). Never provider API keys, screen content, element tables, frames, speech, transcripts, workflows, settings, the audit log or diagnostics.
- **AC3.** Stop, pause, the kill switch, Revoke all, the permissions panel, the activity log, local data deletion and everything already stored on the device work signed out, with no network and with Google unreachable. No account call is ever on their code path and none of them waits for one.
- **AC4.** Without `config/accounts.json` at build time: no account UI, no account strings reachable, no request to any Google sign-in host, no new permission, dependency, manifest entry, CSP source or entitlement. (The stricter protected-package entry of section 5 is data for the gate, applies to every build and is not account code.)
- **AC5.** Requests carrying a credential go only to the fixed hosts of section 2.1 over TLS. Hosts are compile-time constants; no setting, config value or server response can change them. Redirects are not followed.
- **AC6.** A token, password, authorization code, PKCE verifier, nonce or `sessionId` never appears in a log, the audit log, diagnostics, an export, a crash message, an error shown to the person, a backup, a URL built by Updraft (query or path), a notification or a model prompt.
- **AC7.** Every ID token is checked before use (section 4.3). A sign-in response is accepted only if it answers a request this app instance started less than 10 minutes ago (state, nonce, `sessionId` or PKCE verifier matching, single use) while the `AuthLatch` is held.
- **AC8.** No action is dispatched, no run starts and no confirmation can be answered while the `AuthLatch` is held. Updraft's sign-in and account screens and the system account surfaces are protected (section 5). The agent, voice, workflows and exported entry points cannot open, fill, submit or dismiss them.
- **AC9.** Deleting an account, changing a password, linking or unlinking a sign-in method each require a re-authentication made in the same foreground session, at most 5 minutes earlier, by the same account (`localId` equal).
- **AC10.** The apps never tell whether an email address has an account, beyond what the service itself reveals at sign-up (3.9).
- **AC11.** The repository and every build output contain no client secret, service-account key, Apple private key or refresh token. The config validator rejects them (6.2).
- **AC12.** No picture, OCR text or element table of an account surface (Updraft's account screens, the Google and Apple sheets, a second-factor secret) reaches a model, a frame store or a log. Android: the screens are `FLAG_SECURE` and Updraft's own windows are protected (A3, A4). iOS, both apps: when the latch is acquired the app asks the broadcast extension to finish (the existing stop notification); every frame that still arrives while the latch is held is discarded unread (no hash kept, no OCR, no `FrameStore` write); a second-factor secret is not shown while `UIScreen.main.isCaptured` is true. Web: the screenshot surface is the practice phone only, which never contains the account dialog.

---

## 2. Service surface

### 2.1 Hosts (complete)

| Host | Used by | For |
|---|---|---|
| `identitytoolkit.googleapis.com` | all | accounts: sign-up, sign-in, lookup, update, delete, out-of-band email, password policy, second factor, Apple token revocation |
| `securetoken.googleapis.com` | all | refresh token to ID token |
| `oauth2.googleapis.com` | iOS only | Google authorization code + PKCE verifier to Google ID token |
| `accounts.google.com` | web (top-level navigation), iOS (inside `ASWebAuthenticationSession`) | Google's own sign-in page. Updraft code makes no request to it |
| `appleid.apple.com` | iOS, by the OS only | Sign in with Apple sheet (`AuthenticationServices`) |

Android's Google sign-in adds no host: Credential Manager talks to Google Play services over IPC.

### 2.2 REST methods used

All `POST`, JSON, `?key=<API key>` in the query as documented [R1] (the key is public configuration, section 6.4), the
credential always in the body. `v1` unless noted. Response fields not listed are ignored and never stored.

| Purpose | Method | Request (essentials) | Notes |
|---|---|---|---|
| Sign up | `accounts:signUp` | `email`, `password`, `returnSecureToken:true` | `EMAIL_EXISTS`, `WEAK_PASSWORD`, `TOO_MANY_ATTEMPTS_TRY_LATER`, `OPERATION_NOT_ALLOWED` |
| Sign in | `accounts:signInWithPassword` | `email`, `password`, `returnSecureToken:true` | With enumeration protection the failure is `INVALID_LOGIN_CREDENTIALS` [R8]; may return `mfaPendingCredential` instead of tokens |
| Sign in / link with Google or Apple | `accounts:signInWithIdp` | `requestUri`, `postBody`, `returnSecureToken:true`, `returnIdpCredential:false`; plus `idToken` to link; plus `sessionId` on web | Fields per [R9]. Android and iOS: `postBody` = `id_token=<token>&providerId=google.com` (Apple: `providerId=apple.com&nonce=<raw nonce>`), `requestUri` = `http://localhost` as documented [R1]. Web: 9.3 |
| Start web Google flow | `accounts:createAuthUri` | `providerId:"google.com"`, `continueUri`, `sessionId`, `authFlowType:"CODE_FLOW"`, `customParameter:{prompt:"select_account"}` | **Never** sent with `identifier` (that is the enumeration lookup). 120 per IP per hour [R14] |
| Refresh | `securetoken…/v1/token` (form) | `grant_type=refresh_token`, `refresh_token` | Definitive failures: `TOKEN_EXPIRED`, `USER_DISABLED`, `USER_NOT_FOUND`, `INVALID_REFRESH_TOKEN` |
| Who am I | `accounts:lookup` | `idToken` | `emailVerified`, `providerUserInfo[].providerId`, `validSince`, `disabled`, `createdAt`, `mfaInfo` |
| Send verification | `accounts:sendOobCode` | `requestType:"VERIFY_EMAIL"`, `idToken`, header `X-Firebase-Locale` | |
| Send password reset | `accounts:sendOobCode` | `requestType:"PASSWORD_RESET"`, `email`, header `X-Firebase-Locale` | With enumeration protection: no error tells whether the address exists [R8] |
| Change password | `accounts:update` | `idToken`, `password`, `returnSecureToken:true` | Old tokens expire [R15]; store the new pair |
| Add a password to a Google account | `accounts:signUp` with `idToken`, `email`, `password` | | The form enumeration protection requires [R8] |
| Unlink | `accounts:update` | `idToken`, `deleteProvider:[…]` | Refused locally when it would leave no method |
| Drop profile fields | `accounts:update` | `idToken`, `deleteAttribute:["DISPLAY_NAME","PHOTO_URL"]` | After every federated sign-in (data minimisation, 12.9). Field name **(unverified)**: confirm in the `accounts.update` reference before coding |
| Delete | `accounts:delete` | `idToken` | `CREDENTIAL_TOO_OLD_LOGIN_AGAIN` if the sign-in is old |
| Password policy | `GET v2/passwordPolicy` | | Read when the sign-up or change-password screen opens |
| Apple revocation | `v2/accounts:revokeToken` | `providerId:"apple.com"`, the fresh authorization code, `idToken` | Exists [R2]; body field names **(unverified)**: confirm in the v2 reference |
| TOTP (phase 5 only) | `v2/accounts/mfaEnrollment:start|finalize|withdraw`, `v2/accounts/mfaSignIn:finalize` | | Exist [R2]; body shapes **(unverified)**, confirm before coding |

Not used, on purpose: `createAuthUri` with an email, email-link sign-in, phone/SMS, anonymous sign-in, custom tokens,
change of email address (v1: delete and sign up again), any `projects.*` admin method (needs a service account, which
never ships in a client).

---

## 3. Flows (same on every platform; platform sections only add the Google and Apple credential step)

State machine, one per app process, pure code in the shared account module of each platform:

`NotConfigured` → (config present) `SignedOut` ⇄ `Pending` (password account, address not verified) → `SignedIn` ;
any → `SecondFactorNeeded` (transient) ; `SignedIn`/`Pending` → `SignedOut` on sign-out, deletion or a definitive refresh failure.
A network failure never changes the state.

### 3.1 Email sign-up

1. Screen opens: `AuthLatch` held (section 5). Fetch the password policy; if that fails use the built-in floor (3.10).
2. Person types email and password (password twice is not required; a show/hide control is). Local checks: email shape (one `@`, at most 254 bytes, no control characters), password rules (3.10).
3. `signUp`. Success: seal the refresh token, state `Pending`, then `sendOobCode VERIFY_EMAIL` once.
4. `EMAIL_EXISTS`: show "Could not create the account. If you already have one, sign in or reset your password." Do not switch screens automatically.
5. `Pending` screen: "We sent a link to <address>. Open it, then come back." Buttons: *I have verified* (refresh, then `lookup`; `emailVerified` true moves to `SignedIn`), *Send again* (one per 60 s, five per day per install), *Use another address* (deletes the pending account after password re-entry), *Sign out*.

A `Pending` account is shown as "not verified" everywhere and counts as signed in only for `requireSignIn`'s first-run gate
after verification, never before (7.1). This is half of the pre-hijacking defence (3.6).

### 3.2 Email sign-in

`signInWithPassword`. Every one of `INVALID_LOGIN_CREDENTIALS`, `EMAIL_NOT_FOUND`, `INVALID_PASSWORD`, `USER_DISABLED`
maps to one sentence: "Email or password is incorrect." `TOO_MANY_ATTEMPTS_TRY_LATER` and the local limiter (3.12) show
"Too many attempts. Try again in N minutes." A response with `mfaPendingCredential` goes to 3.8.

### 3.3 Password reset

One field (email), one button. Whatever the server answers (including an error other than a network failure or rate limit),
show "If an account exists for that address, we sent a reset link." The link opens Firebase's hosted page (K13); the new
password is typed there, in the system browser, never in Updraft. A reset expires every existing session of that account [R15].

### 3.4 Google sign-in (the credential step is per platform: 9.3, 10.4, 11.2)

After the platform step produced either a Google ID token (Android, iOS) or a callback URL (web):
`signInWithIdp`. Then, in order:

1. `needConfirmation:true`: an account with this email exists and the provider's email is not trusted for it. **Never link automatically.** Discard the response, state stays `SignedOut`, show: "An account with this email already exists. Sign in the way you did before, then add Google from the Account screen." No list of methods is shown (AC10).
2. `mfaPendingCredential` present: 3.8.
3. Validate the returned Firebase ID token (4.3), seal the refresh token, discard `oauthAccessToken`, `oauthIdToken`, `rawUserInfo`, names and photo URL without storing them, call the profile-field removal of 2.2.
4. `isNewUser:false` and this install has never held this `localId` (the install keeps salted SHA-256 hashes of the last 8 `localId` values beside the sealed blob, never the ids): call `lookup`, then show the *existing account* notice (3.6). The notice names the creation date and **every sign-in method the account has now**, marks each method this device did not just use ("Password: not set on this device"), and stays as a banner on the Account screen until the person chooses *It is mine* or *Start fresh*. It is not a toast and it is not shown "once and gone". Showing the methods here does not break AC10: the person has just proved they own the address.

### 3.5 Linking and unlinking (Account screen, signed in, AC9)

- *Add Google*: platform credential step, then `signInWithIdp` with the current `idToken`. `FEDERATED_USER_ID_ALREADY_LINKED` or `EMAIL_EXISTS`: "That Google account already belongs to another Updraft account." Nothing is merged, ever.
- *Add a password*: only when the email is verified; `signUp` with `idToken` (2.2).
- *Remove a method*: `deleteProvider`; refused when it is the last one. iOS: removing Apple first revokes Apple's token (11.3).

### 3.6 Pre-hijacking and account takeover through linking

Settings the owner must keep: **"Link accounts that use the same email"** (one account per email) and email enumeration
protection on (12.3). Documented behaviour [R15]: an email is *verified* when the person completed the email flow or a
trusted provider vouches for it (Google for addresses Google issued, Apple always); a trusted provider signing in to an
account created by an untrusted method **overwrites** the untrusted method; an untrusted method arriving at an existing
account raises a linking error instead of signing in.

| Case | What happens | Our handling | Residual |
|---|---|---|---|
| **A. Classic pre-hijack.** Attacker signs up with the victim's address and a password, never verifies. Victim later uses Google | Google is trusted for that address: the password is removed and the account becomes the victim's [R15]. The attacker's refresh token from sign-up may still work **(unverified: the docs do not say it is revoked)** | (1) An unverified account is `Pending` and gets nothing. (2) The victim sees the *existing account* notice: "This account already existed (created <date>). If you did not create it, start fresh." *Start fresh* = re-authenticate, `accounts:delete`, sign in again: a new `localId`, and every old refresh token dies with `USER_NOT_FOUND`. (3) T-FUTURE (section 8) | Until the victim acts, the attacker's session can read the email address and delete the account. It holds nothing else, by K2 |
| **A2. The victim verifies the attacker's account.** Attacker signs up with the victim's address and a password. The victim opens the unsolicited "verify your address" link (or an agent taps it in the victim's mail app: T23) | The address is now *verified* and the password is the attacker's. A later Google sign-in by the victim is then case D: both methods stay on the account [R15] | The existing-account notice (3.4 step 4) shows "Password: not set on this device" and offers *Start fresh* and *Send me a reset link* (`sendOobCode PASSWORD_RESET` to the account's own address; the reset expires every session [R15]). **(owner)** the first line of the verification email says "If you did not just create an Updraft account, do not open this link" (section 12 step 9) | Until the victim acts, the attacker can sign in to an account that holds nothing (K2). T-FUTURE: `emailVerified` is necessary, never sufficient |
| **G. A method planted before the victim arrives.** The attacker of A or A2 links their own Google account, or keeps a session, by calling the REST API directly (AC9 is a client rule; it does not bind an attacker) | The account carries a provider the victim never added, and the service raises a linking error or keeps both, depending on the provider **(unverified: not stated in [R15])** | Same notice: `lookup` lists every provider. A sign-in that fails with a linking error (3.4 step 1) on an address the person owns is told: "Reset the password from the sign-in screen, sign in with it, then remove the methods you do not know." *Start fresh* removes everything | As A |
| **B. Reverse.** Victim has a Google account. Attacker tries to add a password | `signUp` answers `EMAIL_EXISTS`; a reset email goes to the victim only | Nothing to do | Sign-up reveals that the address is registered (3.9) |
| **C.** Victim has a verified password account. Attacker controls a Google account showing the same address on a domain Google did not issue | Untrusted: `needConfirmation` | 3.4 step 1: refuse, never auto-link | None identified |
| **D.** Victim has a verified password account and later uses Google with an address Google issued | Trusted: both methods end on the same account | Accept; show "Google was added to your account" | None |
| **E.** Attacker gets a victim to complete a Google sign-in the attacker started (login CSRF, session fixation) | | AC7: `sessionId`/state/nonce/PKCE bound to this app instance, single use, 10 minutes, unsolicited responses ignored | None identified |
| **F.** Attacker with a stolen session tries to lock the owner out (change password, add own Google, enrol TOTP) | | AC9 re-authentication for each; a password reset by the real owner expires all sessions | A session stolen together with the password is the owner's account, as anywhere |

### 3.7 Sign-out, sign out everywhere, deletion

- **Sign out (this device).** Wipe the sealed refresh token and its vault key, zero the in-memory ID token, clear pending flow state; Android also calls `clearCredentialState()`. Works offline. The refresh token is not revoked at the server: no client method exists for that. Say so in the confirmation text only if asked ("Other devices stay signed in").
- **Sign out everywhere.** No client REST method revokes refresh tokens; that is an Admin operation and Updraft has no server. What exists:
  - Password accounts: *Change password* (re-authenticate, `accounts:update`) expires every other session [R15]. The Account screen labels it "Change password and sign out other devices".
  - Google-only and Apple-only accounts: *Delete account* is the only client-side way to end all sessions; the person may sign up again (nothing is lost, K2). The Account screen says this plainly instead of showing a button that does not work.
  - **(owner)** can disable or delete a user in the Firebase console.
  - Every client learns about it: when signed in, at most once per 24 h on app start or foreground, refresh and `lookup`; a definitive failure signs out locally. This daily request is disclosed in the privacy copy (12.9). It is skipped while a run is active and never delays the UI.
- **Delete account** (Settings → Account → Delete account; reachable in at most three taps from the first screen, also from the `requireSignIn` wall):
  1. Explain what is deleted (the account record: email, sign-in methods, identifiers, timestamps) and what is not touched (everything on this device).
  2. Re-authenticate now with a method of this account: password field, or the Google step, or the Apple step. The new response's `localId` must equal the current one, else stop.
  3. Apple accounts: `v2/accounts:revokeToken` with the fresh authorization code; a failure is shown and does not block step 4.
  4. `accounts:delete`. On `CREDENTIAL_TOO_OLD_LOGIN_AGAIN` go back to 2 once.
  5. Local sign-out. Show "Your account was deleted."
  Offline: "Deleting an account needs a connection. Nothing on this device depends on it." There is no "deactivate" variant.
- **Web deletion link (Google Play requires one [R13]).** The web app at the owner's origin with `#account` is that link: sign in, delete. **(owner)** If the owner does not host the web app, a static page with a support contact is needed instead; that is outside this spec.

### 3.8 Second factor (optional; phase W5/AA5/IA5; needs Identity Platform)

TOTP only. Enrolment requires a verified email [R10] and AC9. The shared secret is shown once as text and as a QR drawn
locally (no network), on a `FLAG_SECURE`/protected screen, and is never stored by Updraft. Sign-in: on
`mfaPendingCredential`, ask for the 6 digits, `mfaSignIn:finalize`. Recovery codes do not exist in this service: the
enrolment screen says "If you lose your authenticator, you lose this account; you can make a new one", which is acceptable
only because of K2. Removing the factor: AC9, `mfaEnrollment:withdraw`, then sign in again [R10].
Clients built before this phase: on `mfaPendingCredential` show "This account uses two-step sign-in, which this version
does not support yet" and stay signed out.

### 3.9 Email enumeration

Protection stays on (default for projects created after 2023-09-15 [R8]). Client rules: one sentence for every sign-in
failure (3.2); one sentence for every reset request (3.3); no lookup of sign-in methods; no "this address uses Google" hint;
identical timing is not attempted (the service's own timing is outside our control). **Known gap, stated by Google:**
`signUp` still answers `EMAIL_EXISTS` [R8]. Mitigations available without a server: the per-IP sign-up quota (100 per hour
[R14]) and verification before an account counts. Google's other advice (App Check, reCAPTCHA) is not available to REST
clients (K12).

### 3.10 Password policy

**(owner)** sets, in the console: mode *Require*, minimum length **12**, no character-class rules, *force upgrade on
sign-in* off [R16]. Whether the console offers the policy without the Identity Platform upgrade is **(unverified)**; either
way every client enforces the same floor locally before sending:

- length 12 to 128 characters after NFC normalisation is **not** applied (the bytes typed are the bytes sent); the fetched policy may raise the minimum, never lower it below 12;
- not equal (case-folded) to the email, its local part, or the word "updraft"; not one of a bundled list of 200 common passwords (`shared/data/common-passwords.json`, hand-kept, no network);
- no strength meter that pretends precision; one line of advice: "Use a long phrase or a password manager."

The password field is a platform secure field: autofill and password managers allowed, no clipboard code of ours, never
spoken by TTS, never filled by voice, never part of an element table (A4 already guarantees that on Android).
The service has no breached-password check; this is a stated limit.

### 3.11 App Check feasibility without an SDK

| Platform | Could mint a token over REST? | Verdict |
|---|---|---|
| iOS | Yes in principle: `DCAppAttestService` natively, then `firebaseappcheck.googleapis.com/v1/projects/*/apps/*:generateAppAttestChallenge`, `:exchangeAppAttestAttestation`, `:exchangeAppAttestAssertion` [R11] | Feasible, not built in v1 |
| Android | Needs a Play Integrity token: the Play Integrity library (another Play dependency) and a Play-installed app; sideloaded `full` builds would fail | Not acceptable |
| Web | Needs reCAPTCHA Enterprise, a third-party script | Forbidden by the CSP |

So App Check enforcement for Authentication (a Preview feature [R17]) stays **off**, and the same goes for reCAPTCHA
enforcement on email/password sign-in: with either in *enforce* mode every REST call from Updraft fails. A later, separate
step may add App Attest for the iOS OAuth clients only ("Google Identity for iOS" is listed as protectable [R17]).

### 3.12 Rate limiting

Server side (the real limit): the service's abuse detection (`TOO_MANY_ATTEMPTS_TRY_LATER`), 100 sign-ups per IP per hour,
120 `createAuthUri` per IP per hour, daily email quotas (Spark: 1,000 verification and 150 reset emails a day) [R14];
**(owner)** may lower the per-minute Identity Toolkit quotas and set a budget alert (12.7).

Client side (courtesy and UX, not security; anyone can call the REST API directly): one `AttemptLimiter` per install,
persisted outside the vault with no account data in it: after each failed password attempt wait 1, 2, 4, … up to 60 s
(reset on success or after 15 minutes); resend and reset emails one per 60 s and five per day; after
`TOO_MANY_ATTEMPTS_TRY_LATER` a 5 minute pause; no automatic retry of any request that carries a password or a one-time
code; refresh retries at most three times on network errors or 5xx with jitter, then waits for the next trigger.

---

## 4. Tokens

### 4.1 What exists

| Thing | Lifetime | Where it lives |
|---|---|---|
| Firebase refresh token | until password change, deletion, disablement | sealed vault (4.2) |
| Firebase ID token (JWT) | about an hour (`expiresIn`) | memory only; fetched lazily, single-flight, renewed when under 5 minutes remain |
| Google ID token (Android, iOS) | minutes | memory, from the credential step to the `signInWithIdp` call, then dropped |
| Google access token (iOS code exchange returns one; web broker may return one) | an hour | never stored, never used, dropped with the response object. Scopes are `openid email` only |
| Authorization code, PKCE verifier, nonce, state, `sessionId` | one flow, at most 10 minutes | memory (native); `sessionStorage` (web, because the page reloads) |
| `mfaPendingCredential` | one flow | memory |

No token is ever sent to a model provider, put in a prompt, or readable by the agent loop.

### 4.2 Sealing (a second vault, separate from API keys so "Revoke all" semantics and the key lock stay untouched)

| Platform | Mechanism |
|---|---|
| Android | A second `SealedVault` (`android/app/.../data/Vault.kt`): file `account.vault` in `noBackupFilesDir`, Keystore alias `updraft.account.v1`, AAD `updraft.account.android.v1`, StrongBox when present, `setUnlockedDeviceRequired(true)`, no user-authentication requirement. Content: `{"rt": "<refresh token>", "uid": "<localId>"}` |
| iOS | Keychain generic password, service `dev.updraft.account`, account `session`, `kSecAttrAccessibleWhenUnlockedThisDeviceOnly`, not synchronisable, in the **app's private** access group, never the group shared with extensions (extensions never need an account) |
| Web | A second vault instance from `js/vault.js`: non-extractable AES-GCM key under the IndexedDB key `wrap.account`, AAD `updraft.account.v1`; the sealed blob in IndexedDB under `account`. On a risky origin (`js/origin.js`) or when the vault is unavailable, sign-in is not offered at all (9.2) |

Email address and `emailVerified` for display are kept next to the sealed blob (they are in the account record anyway) but
never in the settings blob, so settings export, diagnostics and the audit log cannot carry them. The audit log records only
`account.signin`, `account.signout`, `account.deleted`, `account.link`, with no identifier.

The honest limit is the vaults' existing one: sealing protects copied files and backups, not a compromised OS, and on the
web not a script running in the page.

### 4.3 Validation

A JWT is split on dots (exactly three parts), base64url-decoded with a strict decoder, parsed with the platform JSON parser,
at most 8 KiB. Clock skew allowance 300 s.

| Token | Checks (all must pass) |
|---|---|
| Firebase ID token | header `alg` = `RS256`; `iss` = `https://securetoken.google.com/<projectId>`; `aud` = `<projectId>`; `sub` non-empty, at most 128 characters, equal to the response's `localId`; `exp` in the future; `iat` and `auth_time` not in the future |
| Google ID token, Android | `iss` ∈ {`https://accounts.google.com`, `accounts.google.com`} [R18]; `aud` = the configured **web** client id (`serverClientId`); `nonce` = the nonce of this request (constant-time compare); `exp` in the future; `email_verified` present |
| Google ID token, iOS | same, with `aud` = the configured **iOS** client id of this app, and `azp`, if present, equal to it |
| Apple identity token, iOS | `iss` = `https://appleid.apple.com`; `aud` = this app's bundle id; `nonce` = lowercase hex SHA-256 of the raw nonce; `exp` in the future |

**Signatures.** No client verifies an RS256 signature locally, deliberately, and nothing local relies on one: the Google and
Apple tokens are verified by Identity Toolkit when it accepts them (a forged one is rejected with `INVALID_IDP_RESPONSE`),
and the Firebase ID token is only ever sent back to Google, which verifies it on each call. The local checks bind a
response to *our* request (nonce, audience) and catch configuration mistakes. Because of AC1 a forged token that somehow
passed would change a label on a screen and nothing else. T-FUTURE: any future backend must verify the Firebase ID token's
signature against the Secure Token key set on the server, and must not trust the client's checks.

---

## 5. Agent isolation (hard rule f)

One `AuthLatch` per process: a counter with `acquire(reason)` / `release()`, held while a sign-in, sign-up, reset, account,
deletion or second-factor screen is composed, and while a Google/Apple credential request is in flight (plus 2 s after it
returns, so a late tap cannot land on the result).

While it is held:

1. **Nothing acts.** The Actor refuses every command before the gate (`blocked: sign-in open`), exactly like a pending confirmation (A5). A run in progress is stopped through the normal Stop path *before* the latch is granted; a hands-free session ends. Starting a run, a workflow, a routine or realtime voice is refused. The kill switch, Stop and Revoke all stay fully usable (AC3).
2. **Results are accepted only now.** A Google, Apple or web callback arriving without the latch, or without a matching pending request, is dropped and its parameters are scrubbed (AC7). So even if something drove an account picker later, the outcome goes nowhere.
3. **Voice does not reach these screens.** While the latch is held the microphone session is closed; no voice command opens Account, signs in, signs out or deletes (they are not in the grammar, and a test asserts the instant grammars and the model tool list contain no account verb). Model output cannot navigate to them (no route in `Nav` is reachable from a command). When the latch is released the microphone does **not** reopen by itself: listening starts again only with a new `StartPermit` from a touch (driver.md 13). The streaming voice layer and dictation (the other two specs) are ordinary listening and end with it.
4. **No exported way in.** No intent, deep link, URL scheme, tile, notification action, App Intent or Shortcut opens or advances an account flow (A14 extended).
5. **Nothing looks.** AC12: no frame, OCR pass, element table, screen prefetch or speculative request (REALTIME-VOICE-SPEC 9) is made while the latch is held, on any platform.

Protected surfaces:

| Platform | Surface | Protection |
|---|---|---|
| Android | Updraft's own screens | Already protected: own package (A3). Account screens also set `FLAG_SECURE` and `filterTouchesWhenObscured` |
| Android | Credential Manager sheet and Google account picker | `com.android.credentialmanager` and `com.google.android.gms.credentialmanager` are already in `shared/data/sensitive-packages.json` `protected.packages`. **Add `com.google.android.gms`** (the picker and consent UI run in that package). Hand-kept file: phase AA4 edits it and the JS/Kotlin/Swift consumers pick it up. This entry is in force in **every** build, also one without accounts: any Play services screen inside any app (account pickers, consent, Google Pay sheets shown by that package) can then be neither read nor acted on. That is intended and only stricter; the recorded-screen goldens that contain such a window are regenerated on purpose in AA4 |
| Android | The browser, if the person opens a verification or reset link | Ordinary rules: A4 (password fields), credential-screen detection. Not an Updraft flow; no result returns to the app |
| iOS guide | everything | The guide never acts (`NullHands`), but it **looks**: frames of the broadcast go to the model provider. So the latch also ends the guide session and AC12 applies (broadcast asked to finish, late frames discarded). The account views are reachable only while no guide session is active |
| iOS controller | Updraft's own account screen, the `ASWebAuthenticationSession` sheet, the Sign in with Apple sheet | The board can physically click anything, so: the latch makes `DriveCoordinator` send no command and drop the session to *paused* (H6 extended); `shared/data/sensitive-screens-ios.json` gains the screen texts ("Sign in with Google", "Choose an account", "to continue to", "Sign in with Apple", "accounts.google.com", the localised titles of Updraft's account screens) so these are blocked screens even with no latch; the web session is **ephemeral**, so there is never a one-tap "continue as" row: Google asks for the password, which the controller never types (H5). AC12: the broadcast is asked to finish before the sheet opens, because the person is about to type their Google password on a screen the broadcast would otherwise sample |
| Web | The account dialog and the Google page | The agent acts only through the practice phone's `Surface`; the account UI is app chrome outside it, and the Google page is another document. Opening the dialog stops a run and holds the latch; `js/agent.js`, `js/commands.js`, `js/sandbox.js`, `js/routines.js`, `js/safety.js`, `js/permissions.js` must not import `js/account*.js` (scan test) |

An account never grants or pre-approves a phone permission, an app switch, a capability, an ask-before level or a
hands-free session, on any platform, and signing in never changes a stored one (AC1; tests compare the full settings and
permission state before and after each account operation, byte for byte).

---

## 6. Configuration

### 6.1 One file, git-ignored: `config/accounts.json`

Committed next to it: `config/accounts.example.json` (placeholder values that fail validation on purpose) and
`config/README.md`. `.gitignore` gains `config/accounts.json`. Environment override for CI: `UPDRAFT_ACCOUNTS_CONFIG=<path>`.

```json
{
  "schema": 1,
  "projectId": "example-project-id",
  "requireSignIn": false,
  "secondFactor": "off",
  "web": {
    "apiKey": "AIza...",
    "redirectUri": "https://app.example.org/",
    "google": true
  },
  "android": {
    "apiKey": "AIza...",
    "googleServerClientId": "1234567890-abc.apps.googleusercontent.com"
  },
  "ios": {
    "apiKey": "AIza...",
    "guide":      { "googleClientId": "1234567890-def.apps.googleusercontent.com", "apple": true },
    "controller": { "googleClientId": "1234567890-ghi.apps.googleusercontent.com", "apple": true }
  }
}
```

A platform block may be absent: that platform is then built with no accounts (AC4). `google: false` or a missing client id
means email + password only on that platform. `secondFactor` is `"off"` or `"totp"`.

### 6.2 Validator (`scripts/accounts-config.mjs`, the only reader; Gradle and the iOS script call it and read its JSON output)

- Unknown keys are an error. `schema` must be 1.
- `projectId`: `^[a-z][a-z0-9-]{4,28}[a-z0-9]$`. `apiKey`: `^AIza[0-9A-Za-z_-]{35}$`. Client ids: `^[0-9]{6,20}-[0-9a-z]{6,40}\.apps\.googleusercontent\.com$`.
- `web.redirectUri`: `https:` (or `http://localhost:<port>/` / `http://127.0.0.1:<port>/` for development), no query, no fragment, no credentials, ends with `/`.
- **Secrets are refused** (AC11): any key named like `secret`, `private`, `password`, `token`, `refresh`; any string value starting with `GOCSPX-`, containing `-----BEGIN`, or shaped like a JWT. The error names the key, never the value.
- iOS rule for guideline 4.8: `googleClientId` present requires `apple: true` in the same block; otherwise the build fails with the sentence "Google sign-in on iOS requires Sign in with Apple (App Review 4.8)".
- `requireSignIn: true` with an `ios` block prints a warning quoting 5.1.1(v) (section 7).
- Output: a normalised JSON on stdout for build tools; `--check` exits non-zero on any error; nothing is written unless `--emit=<platform>` is given.

### 6.3 How each platform receives it

| Platform | Mechanism | Default (no file) |
|---|---|---|
| Web | `scripts/build.mjs` and `scripts/serve.mjs` call the validator and write `js/account-config.js` into the output only (`export const ACCOUNT = Object.freeze({...})`); `scripts/headers.mjs` gets `cspFor({ accounts: true })`, which appends `https://identitytoolkit.googleapis.com https://securetoken.googleapis.com` to `connect-src` | The committed `js/account-config.js` is `export const ACCOUNT = null;`. CSP and `_headers` are byte-identical to today (test). The ship list and the service-worker precache are today's plus exactly two files, `js/account-config.js` and `js/account-boot.js`; every other `js/account-*.js` is loaded by a dynamic `import()` from `account-boot.js` only when `ACCOUNT` is not null, and is left out of the ship list otherwise (test) |
| Android | `android/app/build.gradle.kts` runs the validator (`providers.exec`), sets `BuildConfig.ACCOUNT_PROJECT_ID`, `ACCOUNT_API_KEY`, `ACCOUNT_GOOGLE_SERVER_CLIENT_ID`, `ACCOUNT_REQUIRE_SIGN_IN`, `ACCOUNT_SECOND_FACTOR`, and the Gradle flag `updraft.accounts.google` that selects the source set and dependencies of 10.4 | All fields empty strings / false; `AccountConfig.fromBuild()` returns `null`; the Google source set is the no-op one; resolved dependencies equal today's `allowed-deps.txt` |
| iOS | `scripts/native/accounts-ios.mjs` writes `ios/Config/Accounts.xcconfig` (git-ignored) with `UPDRAFT_ACCOUNT_*` build settings, surfaced as `Info.plist` keys `UpdraftAccountProjectId`, `UpdraftAccountApiKey`, `UpdraftAccountGoogleClientId`, `UpdraftAccountApple`, `UpdraftAccountRequireSignIn` per app target; `project.yml` includes the file optionally | `ios/Config/Accounts.default.xcconfig` (committed, all empty). No Sign in with Apple entitlement in the committed entitlements; the script adds it to a generated copy only when `apple: true` |

### 6.4 The API key is public; how the owner restricts it

A Firebase API key identifies the project, it authenticates nobody. It ships in every client and must be treated as
public. Restrict it anyway (12.6): **API restrictions** to *Identity Toolkit API* and *Token Service API* only, which is
the restriction that matters; **application restrictions**, one type per key, so one key per platform [R19]:

| Key | Application restriction | What the client must send |
|---|---|---|
| web | HTTP referrers: the exact origin (`https://app.example.org/*`) | The app's `Referrer-Policy` is `no-referrer`, so account requests set `referrerPolicy: 'strict-origin'` **on those two fetches only** (origin, no path). **(unverified)** that Google accepts an origin-only referrer for the restriction; W0 checks it. If not, the web key keeps API restrictions only |
| Android | package `dev.updraft.android` + SHA-1 of each signing certificate | Headers `X-Android-Package` and `X-Android-Cert` (SHA-1, upper-case hex, no colons, computed at run time from the package's signing info) [R19] |
| iOS | bundle ids of both apps | Header `X-Ios-Bundle-Identifier` [R19] |

Google states that bypassing the Android and iOS restrictions is "straightforward" [R19]: they stop casual reuse of the
key, not an attacker. Abuse of a public key against this API amounts to sign-up spam and email quota exhaustion, bounded by
the quotas of 3.12. Rotation: 12.10.

---

## 7. Optional sign-in and `requireSignIn`

Default (`false`): onboarding's last step shows three choices of equal weight: *Continue with Google* (when configured),
*Use email*, **Continue without an account**. Choosing the third is remembered; Settings → Account offers sign-in later.
Nothing nags.

`requireSignIn: true` **(owner flag)**. Apple's 5.1.1(v): "If your app doesn't include significant account-based features,
let people use it without a login" [R12]. Updraft has no account-based feature (K2), so an iOS build with this flag set is
likely to be rejected; the build warns, the review notes must not claim otherwise, and the recommended value is `false`.

### 7.1 What the wall may and may not cover (AC3)

The wall is one screen shown instead of the task input when the flag is set and this install has no verified signed-in
account. The decision reads local state only and never waits for the network.

| Always available, signed out, offline | Behind the wall |
|---|---|
| Stop, pause, kill switch (every surface: tile, notification, overlay, board button) | Starting a new task (typed, spoken, wake word, realtime) |
| Revoke all, the whole permissions panel, turning the service off | Starting a workflow or routine |
| Activity log, saved answers, recordings, workflows: view, export, delete | Adding a provider key |
| Settings, language, deleting provider keys, local data wipe, diagnostics | |
| Account deletion, sign-out | |

**The wall is a screen, not a check in the run path.** `HostLink.start`, `VoiceController`, the Actor, `Agent`, workflows and the service do not read it and do not import account code (AC1; the import bans of 9.1, 10.1 and 11.1 stay as written). It works because every way to start listening or a run begins with a touch in Updraft's own UI (driver.md 13 and 15: the switch, the ask box, the pill microphone, a workflow's Run button; the tile, notifications, intents and the wake word cannot grant a `StartPermit`), and the wall screen replaces exactly those controls. Two consequences, both tested in T-WALL: sign-out, account deletion and a definitive refresh failure go through the normal Stop path first (listening and any hands-free session end), so no pill microphone survives into the walled state; and anyone who rebuilds the app or drives it another way is not stopped by the wall, which is why section 1 calls it a courtesy.

A session that merely cannot refresh (offline, Google down, 5xx) stays signed in. Only a definitive failure (2.2) or an
explicit sign-out returns to the wall. The practice phone on the web and the safety self-test are never behind the wall.

---

## 8. Threat model

Assets: the account record (email, identifiers); the refresh token; the person's Google/Apple account (never held by
Updraft, but the sign-in ceremony touches it); everything the existing threat models protect (which accounts must not weaken).

| # | Threat | Mitigation | Residual |
|---|---|---|---|
| T1 | **The agent signs in, links, or deletes** (prompt injection says "tap Continue as…") | AC8, AC12, section 5: latch, protected surfaces, results accepted only under the latch, ephemeral session on iOS. Email action links: T23 | Android: another malicious accessibility service; iPhone: none identified beyond AT3's frame interval, during which the latch already blocks |
| T2 | **An account is used to loosen a gate** (a bug or a future feature keys a permission on "signed in") | AC1 with import scans and before/after state tests | A future spec that removes AC1 on purpose |
| T3 | **Refresh token theft from storage** | 4.2 sealing, no backup, this-device-only | Compromised OS; on the web a script in the page |
| T4 | **Token in logs, exports, diagnostics, crash text** | AC6; the logging ban test (`LoggingBanTest`) extended with token shapes; errors map codes to catalogue strings and never echo a server message | None identified |
| T5 | **Token or code in a URL** (history, referrer, server logs) | Credentials only in bodies. Web: the one-time code is in the callback URL once, removed with `history.replaceState` before any other code runs, useless without `sessionId`, and redeemable only by Firebase; `Referrer-Policy: no-referrer` on navigation | The code sits in the address bar for milliseconds and in the browser's session history entry until replaced |
| T6 | **Login CSRF / session fixation / mix-up** | AC7; RFC 9207 `iss` check on iOS (Google advertises `authorization_response_iss_parameter_supported` [R5]) | None identified |
| T7 | **Authorization code interception on iOS** (another app claims the scheme) | PKCE S256; `ASWebAuthenticationSession` delivers the callback to the calling app only | None identified |
| T8 | **App impersonation with our public client ids** (another app shows "Updraft" consent and obtains an ID token for our audience) | Android: Credential Manager binds package and certificate. iOS and web: public clients cannot prevent it; App Attest for the iOS client is a possible later step (3.11) | An impersonator could create or delete the victim's Updraft account record. It holds nothing (K2) |
| T9 | **Pre-hijacking and takeover through linking** | 3.6 | Row A's residual |
| T10 | **Credential stuffing / password guessing** | Service abuse detection, 12-character floor, common-password list, client back-off, optional TOTP | A reused strong password leaked elsewhere: no breached-password check exists |
| T11 | **Email enumeration** | 3.9 | Sign-up reveals registration |
| T12 | **Sign-up spam, email bombing through verification/reset mails** | Per-IP quota, daily email quotas, client cool-downs, API restrictions on the key, budget alert | The owner's daily email quota can be exhausted by an attacker with many IPs; real users then cannot verify until the next day |
| T13 | **Phishing with look-alike emails** ("verify your Updraft account") | Action links go to the project's own Firebase domain; the apps never ask for a code from an email; the UI says "we will never ask you for your password outside this screen" | People click links |
| T14 | **Malicious or mistaken build config** (wrong project, a secret pasted in) | Validator (6.2), fixed hosts (AC5), audience checks fail closed | An owner who points a build at a project they do not control |
| T15 | **Hostile network** | TLS with the platform trust store, no redirects, no cleartext path (Android network security config unchanged), strict JSON size limits (64 KiB per response) | A device with a hostile root certificate installed |
| T16 | **XSS on the web origin steals the session** | Existing CSP, Trusted Types, no third-party script; account code adds no `innerHTML`, no new script source; server strings are rendered as text | As today: a script in the page can use the vault |
| T17 | **Another site on a shared origin** reads the web session | No sign-in on risky origins (9.2) | None on a dedicated origin |
| T18 | **Supply chain of the Android exception** (Play services client libraries in the most privileged app) | Only in builds that ask for it; pinned versions, SHA-256 verification metadata, a second allowlist, manifest surface test, calls confined to one file, R8 strips the rest (10.4) | A compromised upstream release the owner pins. One transitive artifact is an alpha (10.4) |
| T19 | **Stalkerware angle** (an installer signs in with *their* account on someone else's phone) | An account gives no remote view or control: there is no sync and no server (K2). The signed-in address is visible in Settings | None from accounts |
| T20 | **Lost phone** | The vault needs the device unlocked; from another device: change password, or delete the account | Google-only accounts have no remote sign-out except deletion (3.7) |
| T21 | **Owner-side compromise** (console access stolen) | **(owner)** 2-step verification on the Google account, least-privilege IAM, no service-account keys created | Whoever controls the project controls the accounts, not the phones |
| T22 | **Sign in with Apple token left alive after deletion** | 3.7 step 3 | Revocation failure is shown, deletion proceeds |
| T23 | **The agent completes an email action** (an injected message says "tap the link in the Updraft email"; a model with `read` on in the mail app sees a reset link) | A reset link opens a page with a password field, which Updraft never types into (A4). A verification link completes on load, so it cannot be gated on the page: its effect is row A2 of 3.6, handled by the existing-account notice. Link text in a mail body is `sens` content of that app and falls under the cross-app rule (NATIVE 6.5). No Updraft surface ever shows an out-of-band code (K13) | A model-chosen tap on a link inside a permitted mail app can verify an address. That creates or confirms an account that holds nothing (K2). A model that reads a reset link and is allowed to type it elsewhere after the touch-only cross-app confirmation hands the account record to someone else |
| T24 | **Screen capture of a sign-in** (the iPhone broadcast samples the Google password page or a second-factor secret; a frame goes to the model provider) | AC12 | A broadcast the OS does not stop in time yields frames that are discarded unread; nothing identified beyond that |
| T-FUTURE | **A later feature stores data against an account** | Rule for that spec: require `emailVerified` (necessary, never sufficient: 3.6 A2), verify ID-token signatures on a server, treat every pre-existing account as untrusted until its owner re-authenticates after verification, re-run this threat model. Until then AC1 and AC2 forbid it | n/a |

---

## 9. Web

### 9.1 Files

| File | Change |
|---|---|
| `js/account-config.js` | new; committed as `export const ACCOUNT = null;` |
| `js/account-boot.js` | new; always shipped; the **first** import of `js/app.js`. It does two things: the URL scrub of 9.3 step 5 (in every build, so a stray `?code=` never reaches the rest of the app) and, only when `ACCOUNT` is not null and 9.2 holds, the dynamic import of `account-store.js` and `account-ui.js`. It imports nothing else statically and holds no endpoint, key or string |
| `js/account-api.js` | new; the REST client: fixed endpoint constants, `fetch` injected for tests, `redirect: 'error'`, `credentials: 'omit'`, `cache: 'no-store'`, `referrerPolicy: 'strict-origin'`, 15 s timeout, 64 KiB response cap, error-code mapping |
| `js/account-jwt.js` | new; strict base64url, claim checks of 4.3 |
| `js/account-rules.js` | new; email shape, password rules (3.10), `AttemptLimiter` |
| `js/account-store.js` | new; state machine, sealed persistence, single-flight refresh, pending-flow record |
| `js/account-ui.js` | new; dialog (sign-in, sign-up, pending, reset, account, delete), built with `js/dom-safe.js` only |
| `js/account-latch.js` | new; the `AuthLatch`; no import of any other account file. `js/app.js` reads it to stop and refuse runs; it is the web's `ActionHold` and is loaded with the account code (without it nothing can hold it) |
| `js/vault.js` | `createVault({ kv, aad, keyName })`: both new options default to today's values, so the key vault is unchanged |
| `js/app.js`, `index.html`, `css/` | mount point in Settings and the onboarding step; nothing rendered when `ACCOUNT` is null |
| `js/locale-en.js`, `locales/*` | strings (English first; other languages through the existing pipeline) |
| `scripts/headers.mjs`, `scripts/build.mjs`, `scripts/serve.mjs`, `scripts/shiplist.mjs`, `scripts/check-headers.mjs` | 6.3 |
| `sw.js` | no behaviour change; a test proves a navigation to `/?code=…&state=…` is answered by the shell and nothing with a query is cached |

Must **not** import any `js/account*.js`: `agent.js`, `commands.js`, `sandbox.js`, `safety.js`, `permissions.js`,
`routines.js`, `providers.js`, `prompt.js`, `instant.js`, `voice.js` (AC1 scan).

### 9.2 When sign-in is offered

All of: `ACCOUNT` and `ACCOUNT.web` present; secure context; `originRisk(...).risky` false; top-level window; the vault can
create its key; `location.origin + appRootPath` equals `ACCOUNT.web.redirectUri` exactly. Otherwise the Account entry is
absent (not disabled), and no account request is made.

### 9.3 Google on the web (K6)

Why not something else: Google Identity Services is a third-party script (CSP: no); a popup needs a relaxed
`Cross-Origin-Opener-Policy` (no); the secretless implicit flow is "provided only for legacy" and "considered insecure"
in Google's words [R6]; a code exchange at Google's token endpoint needs the client secret [R5][R18], which a static site
cannot hold. Identity Toolkit already holds that secret for the project's web client, and its REST API exposes the same
two calls the Firebase web SDK's own redirect handler uses [R9][R20].

1. Click *Continue with Google* (a real click; `event.isTrusted`). Stop any run, hold the latch.
2. `sessionId` = 32 random bytes, base64url. Save `{ v:1, sessionId, intent: 'signin'|'link'|'reauth', startedAt, uid }` in `sessionStorage['updraft.auth.pending']`; `uid` is the salted hash of the signed-in `localId` for `link` and `reauth`, absent for `signin`.
3. `createAuthUri` (2.2) with `continueUri` = `ACCOUNT.web.redirectUri`. Check the answer: `sessionId` equals ours; `authUri` parses, is `https:`, host exactly `accounts.google.com`, path starts with `/o/oauth2/`; its `redirect_uri` parameter equals our `redirectUri`; it contains `response_type=code`; it carries a non-empty `state` parameter (at most 512 characters), which is saved in the pending record and must equal the callback's `state` in step 5 (AC7). Anything else: abort, clear pending, show a generic error.
4. `location.assign(authUri)`.
5. On every start, in `js/account-boot.js`, before any other module runs: if `location.search` or `location.hash` contains any of `code`, `state`, `error`, `id_token`, `access_token`, `authuser`, `scope`, `prompt`: copy `location.href` into a local variable and immediately `history.replaceState(null, '', ACCOUNT.web.redirectUri path)`.
   - No pending record, or older than 10 minutes, or `ACCOUNT` null: drop the copy. Nothing else happens (unsolicited response, AC7).
   - Pending record present: delete it first (single use), hold the latch, then `signInWithIdp` with `requestUri` = the copied URL, `sessionId`, `returnSecureToken:true`, `returnIdpCredential:false` (and `idToken` when `intent` is `link`). For `link` and `reauth` the account signed in now must hash to the record's `uid`, and for `reauth` the response's `localId` must too; otherwise drop the copy. Continue at 3.4.
6. `error=access_denied` or the person navigating back: state unchanged, "Sign-in was cancelled."

**(unverified, and the gate for phase W4)** This sequence is documented field by field [R9][R20] but was not run against
a real project. Phase W0 (owner, ten minutes, `scripts/accounts-smoke.mjs`) calls `createAuthUri` and prints the
`redirect_uri` and `response_type` Google would be sent. Expected: our `redirectUri` and `code`. If Identity Toolkit
instead insists on its own handler URL (`https://<project>.firebaseapp.com/__/auth/handler`) or on an ID-token response,
stop: the fallback is **Appendix A** and needs the architect's sign-off, because it puts a Google ID token in the URL
fragment for an instant.

---

## 10. Android

### 10.1 Files

Pure JVM, `android/core/src/main/kotlin/dev/updraft/core/account/` (no `android.*`, no Play services type):

| File | Content |
|---|---|
| `AccountConfig.kt` | project id, API key, server client id, flags; `AuthEndpoints.PRODUCTION` (the constants of 2.1) |
| `AuthApi.kt` | the REST client on the existing OkHttp: `followRedirects(false)`, own `OkHttpClient` instance with no cache and no cookies, 15 s timeouts, 64 KiB cap, headers of 6.4 supplied by a `ClientIdentity` interface, typed results, error mapping |
| `Jwt.kt`, `AccountRules.kt`, `AttemptLimiter.kt` | 4.3, 3.10, 3.12 |
| `AccountSession.kt` | state machine, single-flight refresh, `TokenStore` interface, `Clock` injected |
| `AuthLatch.kt` | section 5; read by `Actor` and the run entry points through a one-method interface `ActionHold` declared in `core/act` (so `act` does not import `account`) |
| `GoogleCredentialPort.kt` | `suspend fun request(nonce: String): GoogleCredentialResult` (`Token(idToken)`, `Cancelled`, `Unavailable`, `Failed`); `suspend fun clear()` |

App, `android/app/src/main/kotlin/dev/updraft/android/`:

| File | Content |
|---|---|
| `data/AccountVault.kt` | `TokenStore` on a second `SealedVault` (4.2); `data/Vault.kt` gains nothing but a public way to build a provider for another alias if it lacks one |
| `data/AccountIdentity.kt` | package name and signing-certificate SHA-1 for the key-restriction headers |
| `model/AccountController.kt` | screen state for Compose; holds the latch |
| `ui/AccountScreens.kt` | sign-in, sign-up, pending, reset, account, delete; `FLAG_SECURE` as `ProviderScreen.kt` does |
| `ui/Onboarding.kt`, `ui/SettingsScreen.kt`, `model/Nav.kt`, `AppContainer.kt` | entry points and wiring; everything behind `AccountConfig.fromBuild() != null` |
| `src/googleSignIn/kotlin/.../account/CredentialManagerGoogle.kt` | **the only file that imports `androidx.credentials` or `com.google.android.libraries.identity.googleid`** |
| `src/noGoogleSignIn/kotlin/.../account/CredentialManagerGoogle.kt` | same class name, returns `Unavailable`; compiled when the flag is off |

Must not import `dev.updraft.core.account`: `core/gate`, `core/policy`, `core/act` (except the `ActionHold` interface it
owns), `core/confirm`, `core/kill`, `core/workflow`, `core/agent`, `core/commands`, `core/instant`, `core/driver`, and the
app's `service/`, `overlay/`, `voice/`, `realtime/`, `capture/` (AC1 scan in `SourceScansTest`).

### 10.2 Manifest, network, backup

Without Google sign-in: **no manifest change at all**. `INTERNET` exists; the network security config stays TLS-only; the
account vault is in `noBackupFilesDir`. I14a gains the two fixed hosts of 2.1.

### 10.3 Email flows

As section 3, in Compose, with `KeyboardType.Email` / `KeyboardType.Password`, autofill hints
(`ContentType.EmailAddress`, `NewPassword`, `Password`), no custom clipboard code. Verification and reset links open in
the person's browser from their mail app; Updraft opens nothing.

### 10.4 Google on Android (K7): the N17 exception

**Why Credential Manager.** The alternative in the brief, authorization code + PKCE in a Custom Tab, needs a redirect back
into the app. Google's documentation today: "Custom URI schemes are no longer supported on Android and Chrome apps" and the
loopback redirect is "DEPRECATED for Android" [R3]; the 2023 announcement described an opt-in under *Advanced Settings*
of the client [R4], but the current page states the restriction without any opt-in, so a new project cannot rely on one. An HTTPS App Link redirect would need a web client and
therefore its secret. Using an iOS-type or desktop-type client from Android would misdeclare the app. Credential Manager
is the route Google documents for Android [R21], it binds the request to the package and signing certificate (better than
a browser flow against T8), and its sheet is a system surface that is already protected (section 5).

**Scope of the exception.**

- Artifacts, pinned (present in Google's Maven repository on 2026-12-23 [R22]):
  - `androidx.credentials:credentials:1.6.0`
  - `androidx.credentials:credentials-play-services-auth:1.6.0`
  - `com.google.android.libraries.identity.googleid:googleid:1.2.1`
- Their declared transitive dependencies [R22]: `com.google.android.gms:play-services-auth:21.1.1`, `play-services-fido:21.0.0`, `play-services-auth-blockstore:16.4.0`, `play-services-identity-credentials:16.0.0-alpha08` (an alpha, flagged in T18), `androidx.core:core` (already present, stays at our version). Their own transitives (`play-services-base`, `-basement`, `-tasks` and others) were **not resolved here**: phase AA4 resolves them, records every coordinate and SHA-256 in `gradle/verification-metadata.xml`, and writes the full sorted list to a new `gradle/allowed-deps-accounts.txt`.
- 1.6.0 is chosen over the 1.7.0-alpha03 that Google's sample shows [R21] because it is the newest stable release.
- Added **only** when `updraft.accounts.google` is true. `verifyDeps` compares against `allowed-deps.txt` when it is false (unchanged, so the default build still proves N17) and against `allowed-deps.txt` + `allowed-deps-accounts.txt` when true. Both flavors.
- Code confinement: one file (10.1). A scan test fails if any other source imports `androidx.credentials`, `com.google.android.gms` or `com.google.android.libraries.identity`. No `GoogleApiAvailability`, no `Task` API in our code, no other Play services feature.
- Manifest: the libraries merge components into the manifest. Phase AA4 records the merged manifest of a Google-enabled build, removes with `tools:node="remove"` every merged component that is exported or not needed for Credential Manager (expected candidates, **(unverified)**: `com.google.android.gms.auth.api.signin.RevocationBoundService`, `...signin.internal.SignInHubActivity`), keeps the non-exported ones Credential Manager needs, and extends `ManifestSurfaceTest` with a second expected list for Google-enabled builds. No new permission is acceptable; if a library adds one, stop and ask.
- Nothing from these libraries runs unless the person taps *Continue with Google*. The class is created lazily by `AppContainer`.

**The request.**

1. Tap on *Continue with Google* (a real touch: the same unobscured-touch check the confirmation uses). Stop any run, hold the latch.
2. `nonce` = 32 random bytes, base64url.
3. `GetSignInWithGoogleOption.Builder(serverClientId = config.googleServerClientId).setNonce(nonce).build()` in a `GetCredentialRequest`, `CredentialManager.create(activity).getCredential(activity, request)`. The **button** option only: no bottom sheet at start-up, no `setAutoSelectEnabled`, no automatic sign-in, ever (a sign-in must be something the person did).
4. Result must be a `CustomCredential` of type `GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL`; `GoogleIdTokenCredential.createFrom(data).idToken`. Validate (4.3), then 3.4.
5. `GetCredentialCancellationException`: "Sign-in was cancelled." `NoCredentialException`, a provider-configuration error, or no Play services: hide nothing, say "Google sign-in is not available on this phone. Use email instead." Email sign-in works on every device.
6. Sign-out also calls `clearCredentialState(ClearCredentialStateRequest())` [R21].

The ID token's audience is the **web** client id; the Android OAuth client (package + SHA-1) must exist in the same project
for Google to release a token to this app (12.5). Debug builds have a different certificate and need their own client.

---

## 11. iOS

Nothing under `ios/` has been compiled in this environment; the macOS workflow is the first compile, as for the rest of
the iOS code. Only `AccountKit` is testable on Linux (`swift test`, like `BridgeKit`).

### 11.1 Files

| File | Content |
|---|---|
| `ios/Packages/AccountKit/` (new package: `Package.swift`, `Sources/AccountKit/…`, `Tests/AccountKitTests/…`) | Foundation only. `AccountConfig`, `AuthEndpoints`, `AuthTransport` protocol, `AuthAPI`, `JWT`, `AccountRules`, `AttemptLimiter`, `AccountSession`, `TokenStore` protocol, `PKCE` (verifier 32 random bytes base64url; challenge = base64url(SHA-256)), its own `SHA256.swift` checked against the FIPS vectors (it must not depend on `BridgeKit`: the guide never links bridge code), `GoogleAuthRequest` (builds the authorization URL, parses and validates the callback), `AuthLatch` |
| `ios/App/Platform/KeychainSecretStore.swift` | the service name and access group become initialiser parameters with today's defaults |
| `ios/App/Platform/AccountKeychainStore.swift` | `TokenStore` (4.2) |
| `ios/App/Platform/URLSessionAuthTransport.swift` | ephemeral `URLSessionConfiguration`, no cookies, no cache, a delegate that refuses redirects, 15 s timeout |
| `ios/App/Platform/GoogleWebAuth.swift`, `AppleSignIn.swift` | 11.2, 11.3; the only files importing `AuthenticationServices` |
| `ios/App/Views/AccountView.swift` (+ sign-in, pending, delete views), `OnboardingView.swift`, `SettingsView.swift`, `AppEnvironment.swift` | UI and wiring, absent when the `Info.plist` keys are empty |
| `ios/ControllerApp/…` | the same views through a shared source group; `DriveCoordinator.swift` observes the latch (section 5) |
| `ios/project.yml`, `ios/Config/*.xcconfig`, entitlements | 6.3 |
| `shared/data/sensitive-screens-ios.json` | section 5 (hand-kept; add phrases in every shipped language) |

The share, broadcast and widget extensions get no account code and cannot read the session (private access group).

### 11.2 Google on iOS (K8)

1. Tap, stop any drive, hold the latch. `state` and `nonce`: 32 random bytes each; PKCE verifier and S256 challenge.
2. URL: `https://accounts.google.com/o/oauth2/v2/auth?client_id=<iOS client id>&redirect_uri=<reversed client id>:/oauth2redirect&response_type=code&scope=openid%20email&state=…&nonce=…&code_challenge=…&code_challenge_method=S256&prompt=select_account` [R3][R18].
3. `ASWebAuthenticationSession(url:callbackURLScheme:)` with the reversed client id as scheme, `prefersEphemeralWebBrowserSession = true`, presented from the key window. No `WKWebView` (Google refuses embedded user agents [R3]); no scheme registered in `Info.plist`, so no other entry point exists: the code arrives only in the session's completion handler, and neither app implements `onOpenURL`, `application(_:open:options:)` or a scene URL handler for it (scan test in IA3). Another app that registers the same scheme therefore receives nothing from this session; PKCE covers the case where it starts its own.
4. Callback checks, in order: scheme and path exact; no `error`; `state` equal (constant time); `iss`, if present, equals `https://accounts.google.com`; `code` non-empty and under 2 KiB.
5. `POST https://oauth2.googleapis.com/token`, form body: `client_id`, `code`, `code_verifier`, `grant_type=authorization_code`, `redirect_uri`. No secret (not applicable to iOS clients [R3]). Take `id_token`; drop everything else.
6. Validate (4.3), then 3.4.

Each app (`dev.updraft.ios`, `dev.updraft.ios.controller`) needs its own iOS OAuth client, because the client is registered
per bundle id. **(unverified)** Google's desktop-apps page carries the sentence "Custom URI schemes are no longer supported
due to the risk of app impersonation" next to notes that name only Android and Chrome [R3], while Google's iOS guide
(updated 2026-12-15) still configures the reversed-client-id scheme [R7]. If Google ever refuses the scheme for iOS
clients, the replacement is the same session with an HTTPS callback on an associated domain
(`ASWebAuthenticationSession.Callback.https`, iOS 17.4+), which needs the owner's domain and a web-type client behind the
Identity Toolkit broker of 9.3. Phase IA3 is not started until the owner has seen step 3 succeed once on a device.

### 11.3 Sign in with Apple, and guideline 4.8

Guideline 4.8 [R12]: an app that uses a third-party login "must also offer as an equivalent option another login service"
that limits data to name and email, lets people keep their email private, and does not collect interactions for
advertising. Email + password is the app's own system, not such a service, and the exemption for apps that "exclusively"
use their own system ends the moment Google is offered. So:

- **Google on iOS ⇒ Sign in with Apple on iOS**, enforced by the validator (6.2). An iOS build with email + password only needs neither.
- Apple button and Google button have equal size and position rank; Apple's button follows Apple's style rules.
- Native flow: `ASAuthorizationAppleIDProvider().createRequest()`, `requestedScopes = [.email]` (no name), `request.nonce` = hex SHA-256 of a raw 32-byte nonce. Result: `identityToken` and `authorizationCode`. Validate (4.3), `signInWithIdp` with the **raw** nonce [R23].
- A private-relay address is an address like any other: verification is not needed (Apple is trusted [R15]); **(owner)** registers the Firebase sender with Apple's private relay so reset mails arrive [R23].
- Deletion and unlinking revoke Apple's token (3.7 step 3), which needs the Apple key the owner stores **in the Firebase console only** [R23].
- Sign in with Apple is not offered on Android or the web in v1. Consequence, stated in the Account screen on iOS: "An account made with Apple can be used on other devices only after you add a password to it."

---

## 12. Owner setup, step by step **(owner)**

Console labels are those in Google's documentation on 2026-12-23 and may have moved. References elsewhere of the form
"12.6" mean step 6 of this list; 12.9 is the subsection after it. Never paste a client secret, a
service-account key or the Apple key into the repository, a chat or `config/accounts.json`.

1. **Project.** In the Firebase console add Firebase to the Google Cloud project you want to own the accounts (or create one). Decline Google Analytics. Protect your own Google account with 2-step verification; add no other owners you do not need; create **no** service-account keys.
2. **Sign-in methods** (Authentication → Sign-in method). Enable *Email/Password*; leave *Email link (passwordless)* off. Enable *Google*; set the support email. Leave Phone, Anonymous and every other provider off. Apple: step 8.
3. **Settings** (Authentication → Settings).
   - *User account linking*: **Link accounts that use the same email**.
   - *User actions*: **Email enumeration protection** on [R8].
   - *Password policy*: Require, minimum 12, no character rules, force upgrade off [R16]. If the console asks for the Identity Platform upgrade here, see step 4.
   - *Authorized domains*: add the host of the web app; remove `localhost` from a production project (keep a separate project for development).
   - Leave **App Check enforcement for Authentication** and **reCAPTCHA / bot protection for email sign-in** off or in monitor mode (3.11).
4. **Identity Platform upgrade (optional).** Needed for the TOTP second factor [R10], possibly for the password policy. It changes pricing and limits; read the console's summary before accepting. To enable TOTP afterwards: `PATCH https://identitytoolkit.googleapis.com/admin/v2/projects/<PROJECT_ID>/config?updateMask=mfa` with `{"mfa":{"providerConfigs":[{"state":"ENABLED","totpProviderConfig":{"adjacentIntervals":1}}]}}` and your own `gcloud auth print-access-token` [R10]. Then set `"secondFactor": "totp"`.
5. **Google Auth Platform** (Google Cloud console).
   - *Branding*: app name as on the store listing, support email, home page, privacy policy URL. *Audience*: External; publish to Production. *Data access*: `openid` and `email` only (no verification beyond brand verification is expected for these scopes).
   - *Clients*, all in this same project:
     - **Web**: use the web client the Google provider shows under *Web SDK configuration*. Add *Authorized JavaScript origin* = the web origin and *Authorized redirect URI* = exactly `web.redirectUri`. Its client id goes into `android.googleServerClientId`. Its secret stays in the console.
     - **Android**: package `dev.updraft.android`, SHA-1 of the release signing certificate; a second client for the Play App Signing certificate if you publish on Play; another for debug if you test debug builds.
     - **iOS**: one client per bundle id (`dev.updraft.ios`, `dev.updraft.ios.controller`); ids go into `ios.guide.googleClientId` / `ios.controller.googleClientId`.
6. **API keys** (APIs & Services → Credentials). Create three keys named for web, Android and iOS with the restrictions of 6.4. Restrict or delete the automatically created browser key the same way. Enable only the *Identity Toolkit API* and *Token Service API* on these keys.
7. **Quotas and alerts.** Set a billing budget alert. Look at the Identity Toolkit API quotas and lower "requests per minute" to a value that fits your audience. Know the daily email limits of your plan [R14].
8. **Apple (only if Google is offered on iOS).** Apple Developer: enable *Sign in with Apple* on both app ids; create a Services ID and a key; register the Firebase sender address with the private email relay. Firebase console → Sign-in method → Apple: enable, enter Services ID, Team ID, key id and private key [R23]. Register both iOS bundle ids as apps in the Firebase project so Apple tokens for them are accepted **(unverified: confirm the audience list in the console)**.
9. **Email templates** (Authentication → Templates): sender name, reply-to, languages. Keep the default action URL (K13). Put this sentence first in the verification template, in every language you enable: "If you did not just create an Updraft account, do not open this link." (3.6 A2).
10. **Config and checks.** Copy `config/accounts.example.json` to `config/accounts.json`, fill it, run `node scripts/accounts-config.mjs --check`, then `node scripts/accounts-smoke.mjs` (W0). Build each platform. **Rotation**: if a key is abused, create a new key with the same restrictions, rebuild and ship, then delete the old one; client ids and the project id do not rotate.
11. **Store forms and policy text**: 12.9.
12. **Operating it**: the Users tab lists accounts; *Disable* or *Delete* a user ends their sessions within an hour (the ID-token lifetime) and at their next refresh. Deletion requests that arrive by email are done there too.

### 12.9 What the privacy copy and the store forms must now say (only for builds with accounts configured)

Replacement for the statement in NATIVE-APPS-SPEC 7.5, to be adapted by the owner and not published unreviewed:

> Updraft works without an account. If you choose to create one, your email address, a random account identifier, the
> sign-in method you used (password, Google or Apple) and the times you signed in are stored by Google Firebase
> Authentication in the developer's Google Cloud project; Google also processes your IP address when the app talks to it.
> If you sign in with Google or Apple, that company tells Firebase your email address (and, from Google, possibly your
> name and picture, which Updraft asks Firebase to discard and never shows). The account does not sync or back up
> anything: your API keys, permissions, workflows, activity log, screen content and speech never go to the developer or to
> Firebase. While signed in, the app contacts Google about once a day to check that the account still exists. You can
> delete the account in the app (Settings → Account → Delete account) or at <web link>; deletion removes the record from
> Firebase. Everything else in this policy is unchanged: task data goes only to the model provider you chose, with your key.

"Nothing is collected by the developer" and "Updraft has no server" become false for these builds and must be replaced by
the paragraph above everywhere they appear (README, listing text, `ios/submission/*`, in-app About).

**Google Play Data safety.** Data collected: *Personal info → Email address* (collected, not shared, processed
non-ephemerally, **optional** while `requireSignIn` is false and required when it is true, purpose *Account management*);
*Personal info → User IDs* (same); *Personal info → Name* (same; Google supplies it on Android even though Updraft
discards it). Data encrypted in transit: yes. Account creation: yes, methods username/password and OAuth. Deletion: in-app
path and the web link of 3.7 [R13]. Everything already declared stays as it is.

**Apple App Privacy.** `Data Not Collected` no longer applies. Declare *Contact Info → Email Address*, *Identifiers → User
ID* and *Contact Info → Name*: purpose *App Functionality*, **linked to the user**, not used for tracking. In
`ios/Shared/PrivacyInfo.xcprivacy` the generated build adds `NSPrivacyCollectedDataTypeEmailAddress`,
`NSPrivacyCollectedDataTypeUserID` and `NSPrivacyCollectedDataTypeName` (linked true, tracking false, purpose
`NSPrivacyCollectedDataTypePurposeAppFunctionality`); the committed manifest stays empty for builds without accounts.
In `ios/submission/PRIVACY-LABELS.md` the line "Accounts: none, so no Sign in with Apple and no account-deletion
requirement" is replaced by: accounts optional; Sign in with Apple offered next to Google; deletion at Settings → Account.
Review notes: give App Review a test account (email + password, already verified) and state that sign-in is optional and
what it does (section 1's paragraph).

---

## 13. Test plan: a fake Google, no real project

### 13.1 The fake (`tests/helpers/identity-fake.mjs`, Node, no dependency)

One in-memory implementation of every method in 2.2, used three ways: as an injected `fetch` in web unit tests, as a local
HTTP server for Playwright e2e, and as the source of recorded request/response pairs in `shared/fixtures/accounts/*.json`
that the Kotlin (`MockWebServer`) and Swift (fake `AuthTransport`) tests replay. One behaviour, three consumers, like the
golden parity data.

It implements: users with providers, `emailVerified`, `validSince`, `disabled`; unsigned-but-well-formed RS256-header JWTs
with correct claims; enumeration protection on (default) or off; one-account-per-email with the trusted/untrusted rules of
3.6; `needConfirmation`; refresh rotation; out-of-band "emails" collected in an outbox with a `verify(email)` / `reset(email,
newPassword)` helper standing in for the hosted page; password policy; rate-limit and error injection per method; TOTP with
a fixed clock; `createAuthUri` + a fake `accounts.google.com` page that redirects with `code` and `state`; a fake Google
token endpoint that checks the PKCE verifier; `revokeToken`.

It **asserts on every request** and fails the test otherwise: host in the allowlist of 2.1; method and content type;
no JWT-shaped, code-shaped or password-shaped value in any URL; the API key only as `key=`; required headers of 6.4; body
under 64 KiB; no unknown field (catches a platform sending something it should not, AC2).

### 13.2 Required tests (names are the acceptance criteria; each platform implements the same list where it applies)

| Id | Test |
|---|---|
| T-ABSENT | No config: zero requests recorded over a full scripted session (onboarding, settings, a run); no account string in the rendered UI tree; web CSP/`_headers` byte-identical to before and the ship list larger by exactly `js/account-config.js` and `js/account-boot.js`; Android resolved dependencies equal `allowed-deps.txt` and merged manifest unchanged; iOS `Info.plist` keys empty and no entitlement |
| T-INERT | AC1: import scans; settings + permissions + ask level + hands-free state serialised before and after sign-up, sign-in, link, sign-out, delete are byte-identical |
| T-OFFLINE | AC3: with the fake unreachable and with it hanging forever, Stop, kill, Revoke all, permissions, log, local wipe each complete within their existing budgets, signed in and signed out, `requireSignIn` on and off |
| T-LATCH | AC8: with any account screen open or a credential request pending, the Actor refuses a command, a run cannot start, a pending confirmation cannot be answered; a callback arriving without the latch or without a pending record is dropped; after the latch is released the microphone is still closed until a touch |
| T-CAPTURE | AC12: with the latch held, the frame source, OCR, screen prefetch and the provider fake see zero calls; iOS: frames delivered while the latch is held leave no trace in `FrameStore`; the second-factor secret view is empty while the screen is captured (faked flag) |
| T-FLOWS | every flow of section 3 against the fake: sign-up, pending, verify, sign-in, reset, change password (old refresh token then fails), link, unlink (last method refused), delete with fresh and with stale re-authentication, definitive vs transient refresh failure |
| T-HIJACK | cases A to G of 3.6 scripted against the fake (A2: the fake's `verify(email)` is called by the "victim" for an account the "attacker" made; G: a provider linked through the fake directly); the existing-account notice lists every method and stays until answered; `needConfirmation` never links; *start fresh* yields a new `localId` and kills the old refresh token |
| T-ENUM | one identical message and screen for unknown address, wrong password and disabled user; reset always shows the same sentence; `createAuthUri` is never sent with `identifier` (fake rejects it) |
| T-TOKEN | 4.3 table, one failing case per check (wrong `iss`, `aud`, `sub`, expired, future `iat`, wrong nonce, `alg: none`, four segments, oversized, bad base64url); the refresh token round-trips the vault; a tampered vault file signs out |
| T-SECRETS | AC6: after a full session, logs, audit log, diagnostics, settings export, thrown error texts and the DOM/Compose tree contain no token, code, password or `sessionId` (search by the values the fake issued) |
| T-STATE | web: unsolicited `?code=`, replayed callback, stale (11 min) pending, wrong `sessionId`, `authUri` on another host, callback with `id_token` in the fragment and no pending record: nothing is sent, URL is cleaned. iOS: wrong `state`, wrong `iss`, wrong scheme, `error` present |
| T-CONFIG | validator: every rule of 6.2, including each secret shape; the 4.8 rule |
| T-WALL | 7.1 table, cell by cell; sign-out and deletion end listening before the wall shows; the wall screen has no control that grants a `StartPermit`; scan: no run-path module reads the wall |
| T-RATE | limiter schedule with a fake clock; no automatic retry of password requests; `TOO_MANY_ATTEMPTS_TRY_LATER` pause |
| T-RULES | 3.10: lengths, email-derived passwords, list hits, policy raising the minimum |
| T-GOOGLE-ANDROID | with a fake `GoogleCredentialPort`: token, cancelled, unavailable, failed, wrong nonce, wrong audience; scan: one file imports the libraries; `allowed-deps-accounts.txt` and the second manifest list match |
| T-MFA (phase 5) | enrol needs verified email and re-authentication; sign-in with pending credential; wrong code; withdraw |

### 13.3 What cannot be tested here, and who tests it

Real Google behaviour (W0, the K6 redirect, the web key's referrer restriction, account-linking outcomes on a live
project, Credential Manager on a device with and without Play services, `ASWebAuthenticationSession`, Sign in with Apple,
Apple revocation, email delivery) is **(owner)** on real devices, listed as a new section in
`docs/DEVICE-TEST-CHECKLIST.md` by phase AC9. Until those boxes are ticked the feature is "built against a fake".

---

## 14. Build plan (each phase fits one coding agent; "done" = the listed tests pass and nothing else regresses)

Shared:

| Phase | Scope | Paths | Done when |
|---|---|---|---|
| **AC0a** | Config schema, validator, example, `.gitignore`; `shared/data/common-passwords.json` | `scripts/accounts-config.mjs`, `config/`, `.gitignore`, `shared/data/common-passwords.json`, `tests/unit/accounts-config.test.mjs` | T-CONFIG |
| **AC0b** | The fake (13.1) and its self-tests; the recorded fixtures | `tests/helpers/identity-fake.mjs`, `tests/unit/accounts-fake*.test.mjs`, `shared/fixtures/accounts/` | The fake passes its own flow tests incl. cases A to G; fixtures regenerate deterministically. May run beside AC0a (no shared file) |
| **AC9** | Documentation edits of section 15; privacy copy; owner and device checklists; `SECURITY.md` scope line; pen-test scope | `docs/*`, `README.md`, `SECURITY.md`, `ios/submission/*` | A reviewer finds no remaining "no account" / "nothing is collected" claim that is false for account builds |

Web:

| Phase | Scope | Done when |
|---|---|---|
| **W0 (owner)** | `scripts/accounts-smoke.mjs` against the real project: `createAuthUri` redirect check, referrer-restricted key check | Output matches 9.3's expectation, or Appendix A is chosen |
| **W1** | `js/account-api.js`, `js/account-jwt.js`, `js/account-rules.js`, `js/account-store.js`, `js/account-latch.js`, `js/vault.js` (options only), `tests/unit/account-*.test.mjs` | T-TOKEN, T-RULES, T-RATE, T-FLOWS (unit level), T-SECRETS (unit) |
| **W2** | `js/account-config.js`, `js/account-boot.js` (scrub and gated dynamic import; one new import line at the top of `js/app.js`), `scripts/headers.mjs`, `scripts/build.mjs`, `scripts/serve.mjs`, `scripts/shiplist.mjs`, `scripts/check-headers.mjs`, `sw.js` test | T-ABSENT (web), T-STATE (unsolicited parameters are scrubbed with `ACCOUNT` null), `check-headers` for both variants |
| **W3a** | `js/account-ui.js`: sign-in, sign-up, pending, reset, account, delete; its mount point in Settings (`js/app.js`, `index.html`, `css/`); English strings in `js/locale-en.js` | T-FLOWS, T-ENUM, T-SECRETS as Playwright e2e against the fake server; existing a11y and Trusted Types e2e still pass |
| **W3b** | Onboarding choice, the wall, the latch read in `js/app.js` (stop and refuse runs, close the microphone) | T-WALL, T-LATCH, T-INERT, T-OFFLINE, T-CAPTURE (web) |
| **W4** | Google redirect flow, linking, existing-account notice (`js/account-store.js`, `js/account-ui.js`, `js/account-boot.js`) | T-STATE, T-HIJACK (web) |
| **W5 (optional)** | TOTP | T-MFA |

Android:

| Phase | Scope | Done when |
|---|---|---|
| **AA1** | `core/account/*` and `ActionHold` in `core/act` | T-TOKEN, T-RULES, T-RATE, T-FLOWS, T-HIJACK, T-ENUM on `MockWebServer` with the shared fixtures; `:core` tests green |
| **AA2** | Config in Gradle, `AccountVault`, `AccountIdentity`, `AppContainer` wiring, latch into Actor and run entry points | T-ABSENT (Android), T-LATCH, T-INERT scans, `LoggingBanTest` extended, both flavors |
| **AA3** | Compose screens, onboarding, settings, wall, `FLAG_SECURE`; strings in `strings.xml` and `shared/data/native-locales/en.json` | T-WALL, T-OFFLINE, T-SECRETS, T-CAPTURE (Android), semantics tests for every screen |
| **AA4** | Credential Manager source sets, dependencies, verification metadata, second allowlist, manifest list, `com.google.android.gms` protected | T-GOOGLE-ANDROID; `verifyDeps` green with the flag on and off; a minified release build of both flavors assembles |
| **AA5 (optional)** | TOTP | T-MFA |

iOS (not compiled locally; each phase ends with the macOS workflow green):

| Phase | Scope | Done when |
|---|---|---|
| **IA1** | `AccountKit` package | `swift test` on Linux: T-TOKEN, T-RULES, T-RATE, T-FLOWS, T-HIJACK, T-ENUM, T-STATE (iOS) with the shared fixtures |
| **IA2** | Guide app: Keychain store, transport, config, email flows, account and deletion views, wall; the latch ends a guide session and discards frames (AC12) | T-ABSENT (iOS), T-WALL, T-SECRETS, T-CAPTURE in `AppTests` |
| **IA3** | `GoogleWebAuth`, `AppleSignIn`, revocation, the 4.8 rule | Unit tests on request building and callback validation; scan: no URL-open handler for the callback scheme; owner device check |
| **IA4** | Controller app: same views, latch in `DriveCoordinator`, broadcast finish and frame discard (AC12), sensitive-screen phrases | T-LATCH and T-CAPTURE (controller); a frame containing each new phrase is a blocked screen |
| **IA5 (optional)** | TOTP | T-MFA |

Order: (AC0a, AC0b) → (W1, AA1, IA1 in parallel) → the rest per platform, in the order of the tables → AC9.

### 14.1 Files shared with the other two specs

The real-time voice and phone-coverage specs are built in the same checkout and touch some of the same files. The full list
and the rule are in `docs/PHONE-COVERAGE-SPEC.md` section 9.1; the rule in one line: **a file on that list is edited by at
most one running phase at a time, and a phase that finds an unexpected change in one stops and reports instead of merging by
hand.** The account phases on that list: AA1 (`core/act`: only the new `ActionHold` interface), AA2 (`core/act` Actor check,
`AppContainer.kt`, the run entry points), AA3 and AA4 (`AppContainer.kt`, `shared/data/native-locales/en.json`), AA4
(`AndroidManifest.xml`, `ManifestSurfaceTest.kt`, `shared/data/sensitive-packages.json`, Gradle verification metadata),
W2, W3a, W3b and W4 (`js/app.js`), AC9 (`docs/NATIVE-APPS-SPEC.md`, `shared/spec/driver.md`,
`docs/DEVICE-TEST-CHECKLIST.md`). AA2 SHOULD land before coverage phase C2b, so the `ActionHold` refusal is the first
check in the Actor when the device seam is added. `ManifestSurfaceTest` ends with composable expected lists: base, plus
the Google sign-in list (AA4), plus the hand-off list (coverage C4b); each phase adds its own and leaves the others alone.

---

## 15. Edits to existing documents (applied by AC9; listed so reviewers see the deliberate changes)

| Document | Change |
|---|---|
| `docs/NATIVE-APPS-SPEC.md` N17 | "…or Play Services dependency" gains: "except the Credential Manager artifacts of ACCOUNTS-SPEC 10.4, present only in builds configured for Google sign-in and confined to one file" |
| same, 1.3 | "Deliberately absent: … any Google Play Services" gains the same exception and names `gradle/allowed-deps-accounts.txt` |
| same, 3.3 | A second expected manifest list for Google-enabled builds; still no new permission, no deep link, no custom scheme |
| same, 7.2 | I14a: add the fixed hosts of ACCOUNTS-SPEC 2.1; add AC1 to AC11 by reference; A14 and H6 extended as in section 5 |
| same, 7.5 and `ios/submission/PRIVACY-LABELS.md` | 12.9 |
| `docs/ARCHITECTURE.md` 7 and 8 | assets and trust boundaries gain the account session; CSP section documents the `accounts` variant |
| `SECURITY.md` | In scope: "the optional account feature (sign-in, token storage, account deletion)" |
| `docs/OWNER-CHECKLIST.md`, `docs/DEVICE-TEST-CHECKLIST.md`, `docs/PENTEST-SCOPE.md` | section 12 and 13.3 |

---

## Appendix A. Web fallback if the brokered code flow cannot be used (needs the architect's sign-off)

Direct OpenID Connect with Google, `response_type=id_token`, `response_mode=fragment`, `scope=openid email`, `nonce`
(required), `state`, `prompt=select_account`, `redirect_uri` = `web.redirectUri`, a dedicated web client id in the config.
Google still lists `id_token` among its supported response types [R5] but calls direct use of the implicit flow legacy and
strongly discouraged [R6]. On return: copy `location.hash`, `history.replaceState` at once, require a pending record
(`state`, `nonce`, under 10 minutes, single use), validate the Google ID token as in 4.3 (`aud` = that web client), then
`signInWithIdp` with `postBody` = `id_token=…&providerId=google.com`. Costs against K6: a Google ID token (not a one-time
code) passes through the URL fragment and the page's memory, PKCE does not apply, and Google may withdraw the flow.
Nothing else in this spec changes.

## Appendix B. Sources (fetched 2026-12-23 unless noted)

- [R1] Firebase Auth REST API: <https://firebase.google.com/docs/reference/rest/auth>
- [R2] Identity Toolkit REST reference (v1 and v2 method list): <https://docs.cloud.google.com/identity-platform/docs/reference/rest>
- [R3] OAuth 2.0 for desktop apps (redirect methods, mobile notes; last updated 2026-12-10): <https://developers.google.com/identity/protocols/oauth2/native-app>
- [R4] Custom URI scheme restrictions (2023-10-02): <https://developers.googleblog.com/en/improving-user-safety-in-oauth-flows-through-new-oauth-custom-uri-scheme-restrictions/>
- [R5] Google OpenID discovery document: <https://accounts.google.com/.well-known/openid-configuration>
- [R6] OAuth 2.0 for client-side web applications, implicit flow warning (last updated 2026-12-04): <https://developers.google.com/identity/protocols/oauth2/javascript-implicit-flow>
- [R7] Google Sign-In for iOS, project configuration (last updated 2026-12-15): <https://developers.google.com/identity/sign-in/ios/start-integrating>
- [R8] Email enumeration protection: <https://docs.cloud.google.com/identity-platform/docs/admin/email-enumeration-protection>
- [R9] `accounts.signInWithIdp`: <https://docs.cloud.google.com/identity-platform/docs/reference/rest/v1/accounts/signInWithIdp>
- [R10] Enabling TOTP MFA: <https://docs.cloud.google.com/identity-platform/docs/admin/enabling-totp-mfa>
- [R11] App Check REST reference: <https://firebase.google.com/docs/reference/appcheck/rest>
- [R12] App Store Review Guidelines 4.8 and 5.1.1(v): <https://developer.apple.com/app-store/review/guidelines/>
- [R13] Google Play account deletion requirements: <https://support.google.com/googleplay/android-developer/answer/13327111>
- [R14] Firebase Authentication limits: <https://firebase.google.com/docs/auth/limits>
- [R15] Users in Firebase projects (verified emails, trusted providers, token expiry on password change): <https://firebase.google.com/docs/auth/users>
- [R16] Password authentication, password policy section: <https://firebase.google.com/docs/auth/web/password-auth>
- [R17] App Check overview (supported products): <https://firebase.google.com/docs/app-check>
- [R18] OpenID Connect with Google (ID token validation, parameters): <https://developers.google.com/identity/openid-connect/openid-connect>
- [R19] Manage API keys (restrictions and their headers): <https://docs.cloud.google.com/docs/authentication/api-keys>
- [R20] `accounts.createAuthUri`: <https://docs.cloud.google.com/identity-platform/docs/reference/rest/v1/accounts/createAuthUri>
- [R21] Sign in with Google through Credential Manager: <https://developer.android.com/identity/sign-in/credential-manager-siwg-implementation>
- [R22] Google Maven metadata and POM: <https://dl.google.com/dl/android/maven2/androidx/credentials/credentials/maven-metadata.xml>, <https://dl.google.com/dl/android/maven2/com/google/android/libraries/identity/googleid/googleid/maven-metadata.xml>, <https://dl.google.com/dl/android/maven2/androidx/credentials/credentials-play-services-auth/1.6.0/credentials-play-services-auth-1.6.0.pom>
- [R23] Sign in with Apple on Firebase (nonce, revocation, private relay): <https://firebase.google.com/docs/auth/ios/apple>

Pages were read through a summarising fetcher except [R3], [R6] and [R7], whose text was read directly. Quotations in this
document from the other pages are the fetcher's rendering and should be re-read at the source before they are repeated in
store submissions.
