// Build-time account configuration (docs/ACCOUNTS-SPEC.md 6.3). This committed copy is the default: no accounts. A build with
// config/accounts.json and a web block writes the real object into the OUTPUT only (scripts/build.mjs, scripts/serve.mjs), never here.
// With `null` nothing in the app can reach a Google sign-in host, show an account control or hold an account string in the page.
export const ACCOUNT = null;
