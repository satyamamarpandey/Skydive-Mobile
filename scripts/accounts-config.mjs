#!/usr/bin/env node
// The one reader of config/accounts.json (docs/ACCOUNTS-SPEC.md 6.1 to 6.3). Gradle, the iOS script and the web build call
// it and read its JSON output; nothing else parses the file.
//
//   node scripts/accounts-config.mjs                     print the normalised config as JSON (or {"configured":false})
//   node scripts/accounts-config.mjs --check             validate only; exit 1 on any error; prints warnings to stderr
//   node scripts/accounts-config.mjs --emit=<platform>   print one platform's projection; platform is one of
//                                                        web, android, ios, ios-guide, ios-controller
//   node scripts/accounts-config.mjs --emit=web --out=F  write that projection to F (the only way anything is written)
//
// The file is git-ignored and absent by default (K4, AC4): with no file the answer is {"configured":false}, exit 0, and no
// build tool may turn any account code path on. UPDRAFT_ACCOUNTS_CONFIG=<path> overrides the location (CI); a path that
// is set and missing is an error, never a silent "absent".
//
// Rules (6.2), all enforced, none optional:
//  - unknown keys are an error, schema must be 1, duplicate keys are an error;
//  - formats of project id, API key, client ids, redirect URI;
//  - secrets are refused (AC11): a key named like secret/private/password/token/refresh, a value starting GOCSPX- or
//    containing -----BEGIN or shaped like a JWT (and, stricter than the spec, a Google access/refresh token). The error
//    names the key and never the value;
//  - iOS: googleClientId needs apple:true in the same block (App Review 4.8);
//  - requireSignIn with an ios block is a warning that quotes 5.1.1(v);
//  - placeholders of the example file are refused, so the example can never be built by mistake.

import { readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
export const DEFAULT_CONFIG_PATH = path.join(ROOT, 'config', 'accounts.json');
export const MAX_CONFIG_BYTES = 64 * 1024;

export const PLATFORMS = Object.freeze(['web', 'android', 'ios', 'ios-guide', 'ios-controller']);

export const PROJECT_ID_RE = /^[a-z][a-z0-9-]{4,28}[a-z0-9]$/;
export const API_KEY_RE = /^AIza[0-9A-Za-z_-]{35}$/;
export const CLIENT_ID_RE = /^[0-9]{6,20}-[0-9a-z]{6,40}\.apps\.googleusercontent\.com$/;

export const APPLE_4_8_ERROR = 'Google sign-in on iOS requires Sign in with Apple (App Review 4.8)';
export const REQUIRE_SIGNIN_IOS_WARNING =
  'requireSignIn is true and an ios block is present: App Review 5.1.1(v) says "If your app doesn\'t include significant account-based features, let people use it without a login". '
  + 'Updraft has no account-based feature, so an iOS build with this flag is likely to be rejected. The recommended value is false.';

const SECRET_KEY_RE = /secret|private|password|passwd|token|refresh|credential/i;
const JWT_RE = /^[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]*$/;
const PLACEHOLDER_PROJECT_IDS = new Set(['example-project-id', 'your-project-id', 'my-project-id', 'project-id']);
const RESERVED_HOST_RE = /(^|\.)(example\.(com|org|net)|example|invalid|test)$/i;

// ---------- a strict JSON reader: no duplicate keys, no error text that quotes the file ----------

class ParseError extends Error {}

/** Parses JSON text. Objects are created without a prototype. A duplicate key or any syntax error throws ParseError whose
 *  message holds a position, never a fragment of the text (the file may hold a secret). */
export function parseStrictJson(text) {
  let i = 0;
  const fail = (what) => { throw new ParseError(`${what} at character ${i}`); };
  const ws = () => { while (i < text.length && (text[i] === ' ' || text[i] === '\t' || text[i] === '\n' || text[i] === '\r')) i++; };
  const str = () => {
    if (text[i] !== '"') fail('expected a string');
    const start = i;
    i++;
    while (i < text.length && text[i] !== '"') {
      const c = text.charCodeAt(i);
      if (c < 0x20) fail('control character in a string');
      if (text[i] === '\\') i += text[i + 1] === 'u' ? 6 : 2; else i++;
    }
    if (i >= text.length) fail('unterminated string');
    i++;
    try { return JSON.parse(text.slice(start, i)); } catch { i = start; return fail('bad string'); }
  };
  const value = (depth) => {
    if (depth > 16) fail('nesting too deep');
    ws();
    const c = text[i];
    if (c === '{') {
      i++;
      const o = Object.create(null);
      ws();
      if (text[i] === '}') { i++; return o; }
      for (;;) {
        ws();
        const k = str();
        if (Object.hasOwn(o, k)) fail('duplicate key');
        ws();
        if (text[i] !== ':') fail('expected ":"');
        i++;
        o[k] = value(depth + 1);
        ws();
        if (text[i] === ',') { i++; continue; }
        if (text[i] === '}') { i++; return o; }
        fail('expected "," or "}"');
      }
    }
    if (c === '[') {
      i++;
      const a = [];
      ws();
      if (text[i] === ']') { i++; return a; }
      for (;;) {
        a.push(value(depth + 1));
        ws();
        if (text[i] === ',') { i++; continue; }
        if (text[i] === ']') { i++; return a; }
        fail('expected "," or "]"');
      }
    }
    if (c === '"') return str();
    const m = /^(?:true|false|null|-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?)/.exec(text.slice(i, i + 40));
    if (!m) fail('unexpected character');
    i += m[0].length;
    return JSON.parse(m[0]);
  };
  const v = value(0);
  ws();
  if (i !== text.length) fail('trailing characters');
  return v;
}

// ---------- validation ----------

const isObj = (v) => v !== null && typeof v === 'object' && !Array.isArray(v);

/** A key name that is safe to print: printable, short, and never a secret-looking value pasted as a key. */
function safeName(k) {
  const s = String(k);
  if (s.length > 40 || !/^[\x20-\x7e]+$/.test(s) || looksLikeSecretValue(s)) return '<unprintable or long key>';
  return s;
}

function looksLikeSecretValue(v) {
  if (typeof v !== 'string') return false;
  return v.startsWith('GOCSPX-') || v.includes('-----BEGIN') || JWT_RE.test(v) || /^ya29\./.test(v) || /^1\/\/[0-9A-Za-z_-]{20,}/.test(v)
    || /^AAAA[0-9A-Za-z_-]{20,}:[0-9A-Za-z_-]{20,}$/.test(v);
}

/** Walks the whole tree and reports every secret-shaped key or value. Runs before any other check so a pasted secret is
 *  always reported as one, whatever else is wrong with the file. */
function findSecrets(node, trail, errors) {
  if (Array.isArray(node)) { node.forEach((x, n) => findSecrets(x, `${trail}[${n}]`, errors)); return; }
  if (isObj(node)) {
    for (const k of Object.keys(node)) {
      const here = trail ? `${trail}.${safeName(k)}` : safeName(k);
      if (SECRET_KEY_RE.test(k)) errors.push(`"${here}": a key named like a secret is refused; a client secret, private key or token never goes into this file (AC11)`);
      findSecrets(node[k], here, errors);
    }
    return;
  }
  if (typeof node === 'string' && looksLikeSecretValue(node)) errors.push(`"${trail}": the value has the shape of a secret (client secret, private key, token) and is refused (AC11)`);
}

function unknownKeys(o, allowed, trail, errors) {
  for (const k of Object.keys(o)) if (!allowed.includes(k) && !SECRET_KEY_RE.test(k)) errors.push(`"${trail ? `${trail}.` : ''}${safeName(k)}": unknown key`);
}

function str(o, k, trail, errors, { re, what, required = true } = {}) {
  const at = `${trail}${k}`;
  if (!Object.hasOwn(o, k)) { if (required) errors.push(`"${at}": missing`); return undefined; }
  const v = o[k];
  if (typeof v !== 'string') { errors.push(`"${at}": must be a string`); return undefined; }
  if (re && !re.test(v)) { errors.push(`"${at}": not a valid ${what}`); return undefined; }
  return v;
}

function bool(o, k, trail, errors, dflt) {
  if (!Object.hasOwn(o, k)) return dflt;
  if (typeof o[k] !== 'boolean') { errors.push(`"${trail}${k}": must be true or false`); return dflt; }
  return o[k];
}

/** 6.2: https, or http only for localhost / 127.0.0.1 with a port; no query, fragment or credentials; ends with "/";
 *  and the text is the canonical form (the web build compares it byte for byte with location.origin + the app path). */
export function checkRedirectUri(v) {
  let u;
  try { u = new URL(v); } catch { return 'not a URL'; }
  if (v.includes('?') || v.includes('#')) return 'must have no query and no fragment';
  if (u.username !== '' || u.password !== '' || v.includes('@')) return 'must carry no credentials';
  if (!v.endsWith('/')) return 'must end with "/"';
  if (u.href !== v) return 'not in canonical form (lower-case host, no default port, no stray characters)';
  if (u.protocol === 'https:') {
    if (RESERVED_HOST_RE.test(u.hostname)) return 'is a placeholder host (example.*); put the real origin of the web app';
    return null;
  }
  if (u.protocol === 'http:' && (u.hostname === 'localhost' || u.hostname === '127.0.0.1')) return u.port ? null : 'a development address needs an explicit port';
  return 'must be https: (or http://localhost:<port>/ or http://127.0.0.1:<port>/ for development)';
}

function validateWeb(w, errors) {
  if (!isObj(w)) { errors.push('"web": must be an object'); return null; }
  unknownKeys(w, ['apiKey', 'redirectUri', 'google'], 'web', errors);
  const apiKey = str(w, 'apiKey', 'web.', errors, { re: API_KEY_RE, what: 'API key (AIza followed by 35 characters)' });
  let redirectUri;
  if (!Object.hasOwn(w, 'redirectUri')) errors.push('"web.redirectUri": missing');
  else if (typeof w.redirectUri !== 'string') errors.push('"web.redirectUri": must be a string');
  else {
    const why = checkRedirectUri(w.redirectUri);
    if (why) errors.push(`"web.redirectUri": ${why}`); else redirectUri = w.redirectUri;
  }
  const google = bool(w, 'google', 'web.', errors, false);
  return { apiKey, redirectUri, google };
}

function validateAndroid(a, errors) {
  if (!isObj(a)) { errors.push('"android": must be an object'); return null; }
  unknownKeys(a, ['apiKey', 'googleServerClientId'], 'android', errors);
  const apiKey = str(a, 'apiKey', 'android.', errors, { re: API_KEY_RE, what: 'API key (AIza followed by 35 characters)' });
  const googleServerClientId = str(a, 'googleServerClientId', 'android.', errors, { re: CLIENT_ID_RE, what: 'Google client id (<digits>-<id>.apps.googleusercontent.com)', required: false }) ?? '';
  return { apiKey, googleServerClientId, google: googleServerClientId !== '' };
}

function validateIosApp(b, name, errors) {
  const at = `ios.${name}`;
  if (!isObj(b)) { errors.push(`"${at}": must be an object`); return null; }
  unknownKeys(b, ['googleClientId', 'apple'], at, errors);
  const googleClientId = str(b, 'googleClientId', `${at}.`, errors, { re: CLIENT_ID_RE, what: 'Google client id (<digits>-<id>.apps.googleusercontent.com)', required: false }) ?? '';
  const apple = bool(b, 'apple', `${at}.`, errors, false);
  if (Object.hasOwn(b, 'googleClientId') && !apple) errors.push(`"${at}": ${APPLE_4_8_ERROR}`);
  return { googleClientId, apple, google: googleClientId !== '' };
}

function validateIos(x, errors) {
  if (!isObj(x)) { errors.push('"ios": must be an object'); return null; }
  unknownKeys(x, ['apiKey', 'guide', 'controller'], 'ios', errors);
  const apiKey = str(x, 'apiKey', 'ios.', errors, { re: API_KEY_RE, what: 'API key (AIza followed by 35 characters)' });
  if (!Object.hasOwn(x, 'guide') && !Object.hasOwn(x, 'controller')) errors.push('"ios": needs a "guide" block, a "controller" block, or both');
  const guide = Object.hasOwn(x, 'guide') ? validateIosApp(x.guide, 'guide', errors) : null;
  const controller = Object.hasOwn(x, 'controller') ? validateIosApp(x.controller, 'controller', errors) : null;
  return { apiKey, guide, controller };
}

/** Validates a parsed config object. Returns { ok, errors, warnings, config } where config is the normalised form (defaults
 *  filled in, every key present) and is null when there are errors. Never throws and never puts a value into a message. */
export function validateAccountsConfig(raw) {
  const errors = [];
  const warnings = [];
  if (!isObj(raw)) return { ok: false, errors: ['the file must hold one JSON object'], warnings, config: null };
  findSecrets(raw, '', errors);
  unknownKeys(raw, ['schema', 'projectId', 'requireSignIn', 'secondFactor', 'web', 'android', 'ios'], '', errors);

  if (raw.schema !== 1) errors.push('"schema": must be the number 1');
  let projectId;
  if (Object.hasOwn(raw, 'projectId') && typeof raw.projectId === 'string' && PLACEHOLDER_PROJECT_IDS.has(raw.projectId)) errors.push('"projectId": is the placeholder of the example file; put the real project id');
  else projectId = str(raw, 'projectId', '', errors, { re: PROJECT_ID_RE, what: 'project id (lower-case letters, digits, hyphens; 6 to 30 characters)' });
  const requireSignIn = bool(raw, 'requireSignIn', '', errors, false);
  let secondFactor = 'off';
  if (Object.hasOwn(raw, 'secondFactor')) {
    if (raw.secondFactor === 'off' || raw.secondFactor === 'totp') secondFactor = raw.secondFactor;
    else errors.push('"secondFactor": must be "off" or "totp"');
  }
  if (secondFactor === 'totp') warnings.push('"secondFactor" is "totp": no client supports a second factor yet, so an account that has one is refused politely at sign-in (3.8)');

  const web = Object.hasOwn(raw, 'web') ? validateWeb(raw.web, errors) : null;
  const android = Object.hasOwn(raw, 'android') ? validateAndroid(raw.android, errors) : null;
  const ios = Object.hasOwn(raw, 'ios') ? validateIos(raw.ios, errors) : null;

  if (!Object.hasOwn(raw, 'web') && !Object.hasOwn(raw, 'android') && !Object.hasOwn(raw, 'ios')) warnings.push('no platform block (web, android, ios): every platform is built with no accounts');
  if (requireSignIn && Object.hasOwn(raw, 'ios')) warnings.push(REQUIRE_SIGNIN_IOS_WARNING);

  // the same client id may not stand for two roles: each app has its own iOS client, and a web client is not an iOS client
  const ids = [
    ['android.googleServerClientId', android?.googleServerClientId],
    ['ios.guide.googleClientId', ios?.guide?.googleClientId],
    ['ios.controller.googleClientId', ios?.controller?.googleClientId],
  ].filter(([, v]) => v);
  for (let a = 0; a < ids.length; a++) for (let b = a + 1; b < ids.length; b++) {
    if (ids[a][1] === ids[b][1]) errors.push(`"${ids[a][0]}" and "${ids[b][0]}": must be different clients (each app and the web client have their own)`);
  }

  if (errors.length) return { ok: false, errors, warnings, config: null };
  const config = {
    schema: 1,
    projectId,
    requireSignIn,
    secondFactor,
    web: web && { apiKey: web.apiKey, redirectUri: web.redirectUri, google: web.google },
    android: android && { apiKey: android.apiKey, googleServerClientId: android.googleServerClientId, google: android.google },
    ios: ios && {
      apiKey: ios.apiKey,
      guide: ios.guide && { googleClientId: ios.guide.googleClientId, apple: ios.guide.apple, google: ios.guide.google },
      controller: ios.controller && { googleClientId: ios.controller.googleClientId, apple: ios.controller.apple, google: ios.controller.google },
    },
  };
  return { ok: true, errors, warnings, config };
}

/** Reads and validates a config file. `configPath` null means the default location or UPDRAFT_ACCOUNTS_CONFIG.
 *  A missing default file is not an error (accounts absent); a missing explicit path is. */
export async function loadAccountsConfig({ configPath = null, env = process.env } = {}) {
  const explicit = configPath ?? (env.UPDRAFT_ACCOUNTS_CONFIG ? env.UPDRAFT_ACCOUNTS_CONFIG : null);
  const file = explicit ?? DEFAULT_CONFIG_PATH;
  let text;
  try {
    text = await readFile(file, 'utf8');
  } catch (e) {
    if (e && e.code === 'ENOENT' && !explicit) return { ok: true, configured: false, errors: [], warnings: [], config: null, file };
    return { ok: false, configured: false, errors: [e && e.code === 'ENOENT' ? 'the configured path does not exist' : 'the file could not be read'], warnings: [], config: null, file };
  }
  if (Buffer.byteLength(text, 'utf8') > MAX_CONFIG_BYTES) return { ok: false, configured: false, errors: [`the file is larger than ${MAX_CONFIG_BYTES} bytes`], warnings: [], config: null, file };
  let raw;
  try { raw = parseStrictJson(text); } catch (e) {
    return { ok: false, configured: false, errors: [e instanceof ParseError ? `not valid JSON (${e.message})` : 'not valid JSON'], warnings: [], config: null, file };
  }
  const r = validateAccountsConfig(raw);
  return { ...r, configured: r.ok, file };
}

/** The projection one platform's build tool reads. A platform with no block is { configured:false } and nothing else:
 *  no project id, no key (AC4). */
export function emitFor(config, platform) {
  if (!PLATFORMS.includes(platform)) throw new Error(`unknown platform (expected one of ${PLATFORMS.join(', ')})`);
  const none = { configured: false };
  if (!config) return none;
  const head = { configured: true, schema: 1, platform, projectId: config.projectId, requireSignIn: config.requireSignIn, secondFactor: config.secondFactor };
  if (platform === 'web') return config.web ? { ...head, apiKey: config.web.apiKey, redirectUri: config.web.redirectUri, google: config.web.google } : none;
  if (platform === 'android') return config.android ? { ...head, apiKey: config.android.apiKey, googleServerClientId: config.android.googleServerClientId, google: config.android.google } : none;
  if (platform === 'ios') {
    if (!config.ios) return none;
    return { ...head, apiKey: config.ios.apiKey, guide: config.ios.guide ?? { configured: false }, controller: config.ios.controller ?? { configured: false } };
  }
  if (!config.ios) return none;
  const app = platform === 'ios-guide' ? config.ios.guide : config.ios.controller;
  return app ? { ...head, apiKey: config.ios.apiKey, googleClientId: app.googleClientId, apple: app.apple, google: app.google } : none;
}

// ---------- command line ----------

async function main(argv) {
  const args = argv.slice(2);
  const flag = (name) => args.find((a) => a === `--${name}` || a.startsWith(`--${name}=`));
  const known = (a) => a === '--check' || a.startsWith('--emit=') || a.startsWith('--out=') || a.startsWith('--config=');
  const stray = args.find((a) => !known(a));
  if (stray) { process.stderr.write(`unknown argument "${stray.slice(0, 40)}"\n`); return 2; }
  const emit = flag('emit')?.slice('--emit='.length);
  const out = flag('out')?.slice('--out='.length);
  const cfg = flag('config')?.slice('--config='.length);
  if (flag('emit') && !PLATFORMS.includes(emit)) { process.stderr.write(`--emit needs one of ${PLATFORMS.join(', ')}\n`); return 2; }
  if (out && !emit) { process.stderr.write('--out needs --emit\n'); return 2; }

  const r = await loadAccountsConfig({ configPath: cfg ?? null });
  for (const w of r.warnings) process.stderr.write(`warning: ${w}\n`);
  if (!r.ok) {
    for (const e of r.errors) process.stderr.write(`error: ${e}\n`);
    return 1;
  }
  if (flag('check')) {
    process.stderr.write(r.configured ? 'accounts config: valid\n' : 'accounts config: absent (accounts are off)\n');
    return 0;
  }
  const body = `${JSON.stringify(emit ? emitFor(r.config, emit) : (r.configured ? { configured: true, ...r.config } : { configured: false }), null, 2)}\n`;
  if (out) await writeFile(out, body, { mode: 0o600 });
  else process.stdout.write(body);
  return 0;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main(process.argv).then((code) => { process.exitCode = code; }, () => { process.stderr.write('accounts-config: internal error\n'); process.exitCode = 1; });
}
