// The first module js/app.js imports (docs/ACCOUNTS-SPEC.md 9.1). It does two things and holds no endpoint, key or string.
//
// 1. In EVERY build it scrubs sign-in parameters out of the address bar before any other module runs (9.3 step 5, T5). A
//    callback URL that nobody asked for (no pending sign-in, accounts off, an old bookmark, a hostile link) is copied into a
//    local variable and dropped: nothing is sent anywhere and the parameters never reach the rest of the app or the history.
//    A callback is kept only when this tab has a one-time record of a sign-in it started (9.3 step 5, AC7): the record is removed
//    from sessionStorage first (single use) and the copy is handed to the account code with it; every other copy is dropped.
// 2. Only when js/account-config.js holds a configuration, it loads the account code with a dynamic import. The specifier is
//    built at run time on purpose: the release bundler must not follow it, so a build without a configuration contains no
//    account module at all (the build lists the account files itself when there is one).
import { ACCOUNT } from './account-config.js';

const PENDING_KEY = 'updraft.auth.pending';
const SIGN_IN_PARAMS = ['code', 'state', 'error', 'id_token', 'access_token', 'authuser', 'scope', 'prompt'];

function carries(text) {
  try {
    const p = new URLSearchParams(String(text).replace(/^#\/?\??/, '').replace(/^\?/, ''));
    return SIGN_IN_PARAMS.some((k) => p.has(k));
  } catch { return false; }
}

/**
 * True when a sign-in callback was in the address bar and has been removed. Never throws. `keep(copy)` (optional) receives the
 * copy of the address after it was removed; without it the copy is dropped when this function returns.
 */
export function scrubAddress(loc = globalThis.location, hist = globalThis.history, base = globalThis.document?.baseURI, keep = null) {
  try {
    if (!loc || !hist) return false;
    if (!carries(loc.search) && !carries(loc.hash)) return false;
    const copy = loc.href; // the only place the callback ever lived
    hist.replaceState(null, '', new URL('./', base || copy).pathname);
    if (keep) { try { keep(copy); } catch { /* dropped */ } }
    return copy.length > 0;
  } catch { return false; }
}

/** Removes and returns the one-time sign-in record of this tab (single use, 9.3 step 5), or null. */
export function takePendingRecord(storage = globalThis.sessionStorage) {
  try {
    const raw = storage.getItem(PENDING_KEY);
    storage.removeItem(PENDING_KEY);
    return typeof raw === 'string' && raw.length > 0 && raw.length <= 2048 ? raw : null;
  } catch { return null; }
}

// requireSignIn: the task controls stay out of sight until the account code has decided (the wall is a screen, 7.1); js/app.js removes the marker
if (ACCOUNT && ACCOUNT.requireSignIn === true) { try { globalThis.document?.documentElement.classList.add('account-wait'); } catch { /* cosmetic */ } }

let callback = null; // { url, record }: handed to the account code once, and only when accounts are configured
scrubAddress(globalThis.location, globalThis.history, globalThis.document?.baseURI, (url) => {
  const record = takePendingRecord();
  if (ACCOUNT && record) callback = { url, record };
});

async function loadAccounts() {
  try {
    const dir = './account-';
    const ui = await import(`${dir}ui.js`);
    const handed = callback;
    callback = null;
    return await ui.startAccounts(ACCOUNT, handed ? { callback: handed } : {});
  } catch { return null; }
}

/** Resolves to the account controller, or null: accounts off, not offered here (9.2), or the code failed to load. */
export const accountsReady = ACCOUNT && ACCOUNT.web && globalThis.window ? loadAccounts() : Promise.resolve(null);
