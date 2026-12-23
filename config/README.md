# Account configuration

Updraft's optional sign-in (docs/ACCOUNTS-SPEC.md) is **off unless you create `config/accounts.json`**. The file is
git-ignored. Without it no account code path is reachable, no account screen exists and nothing contacts Google's
sign-in service (AC4).

1. Do the console work in ACCOUNTS-SPEC section 12.
2. `cp config/accounts.example.json config/accounts.json`, then fill in your own values. The example holds placeholders
   that fail validation on purpose.
3. `node scripts/accounts-config.mjs --check` (exit 1 and a list of problems if anything is wrong).

`UPDRAFT_ACCOUNTS_CONFIG=<path>` points the tools at another file (CI). A path that is set and missing is an error.

## What goes in it

Only public configuration: the project id, one API key per platform (restricted in the console, section 6.4) and the
OAuth client ids. A platform block may be left out: that platform is then built with no accounts.

| Key | Meaning |
|---|---|
| `schema` | always `1` |
| `projectId` | the Google Cloud / Firebase project id |
| `requireSignIn` | `false` (recommended). `true` shows a sign-in wall before first use; App Review 5.1.1(v) may reject an iOS build with it |
| `secondFactor` | `"off"` or `"totp"` (no client supports it yet) |
| `web.apiKey`, `web.redirectUri`, `web.google` | the web key; the exact URL of the web app, ending in `/`; Google sign-in on or off |
| `android.apiKey`, `android.googleServerClientId` | the Android key; the **web** client id (the token audience). Leave the client id out for email + password only |
| `ios.apiKey`, `ios.guide`, `ios.controller` | the iOS key; per app `googleClientId` (that app's own iOS client) and `apple` |

On iOS a `googleClientId` requires `"apple": true` (App Review 4.8).

## Never put these here

A client secret (`GOCSPX-...`), a service-account key, a private key, a password, a token or a refresh token. The validator
refuses any key named like one and any value shaped like one, and says which key, never the value. The Apple key and the
web client's secret live in the Firebase and Google Cloud consoles only.

## Tools

```
node scripts/accounts-config.mjs                      normalised JSON on stdout ({"configured":false} when absent)
node scripts/accounts-config.mjs --check              validate only
node scripts/accounts-config.mjs --emit=web           one platform's projection (web, android, ios, ios-guide, ios-controller)
node scripts/accounts-config.mjs --emit=web --out=F   write it to F (nothing is written without --out)
```
