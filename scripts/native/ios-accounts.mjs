#!/usr/bin/env node
// Turns config/accounts.json into the iOS build settings (docs/ACCOUNTS-SPEC.md 6.3). The spec calls this script accounts-ios.mjs; it lives here under the
// ios-*.mjs name so that the iOS phases own it. It is the only thing that gives an iOS build any account value, and it reads the file only through
// scripts/accounts-config.mjs (the one validator: unknown keys, secret shapes, the Sign in with Apple rule 4.8 and the placeholders of the example file are refused).
//
//   node scripts/native/ios-accounts.mjs                write ios/Config/Accounts.xcconfig and ios/Config/Generated/ (entitlements and, per configured app,
//                                                       a privacy manifest); all git-ignored. Run it before `xcodegen generate`.
//   node scripts/native/ios-accounts.mjs --check        validate only, write nothing
//   node scripts/native/ios-accounts.mjs --print        print the xcconfig that would be written
//   --config=<path>   another config file (as UPDRAFT_ACCOUNTS_CONFIG)      --ios=<dir>   another ios/ folder (tests)
//
// With no config file, or with no `ios` block: nothing is generated and any file an earlier run left behind is removed, so a build can never carry
// account values by accident (K4, AC4). The committed `ios/Config/Accounts.default.xcconfig` has every value empty and includes Accounts.xcconfig
// optionally; the committed entitlements never carry Sign in with Apple, only the generated copy does, and only for an app whose block says `apple: true`.
// An app whose block is absent gets no values at all: it is built with no accounts.
// A configured app also gets the privacy manifest of docs/ACCOUNTS-SPEC.md 12.9 (email address, user id and name collected), which its target bundles in
// place of Shared/PrivacyInfo.xcprivacy. The committed manifest is never rewritten.

import { readFile, writeFile, mkdir, rm, access } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { loadAccountsConfig, emitFor } from '../accounts-config.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
export const APPLE_ENTITLEMENT = 'com.apple.developer.applesignin';
/** The Keychain group private to one app: its own application identifier (11.1). */
export const PRIVATE_GROUP = '$(AppIdentifierPrefix)$(PRODUCT_BUNDLE_IDENTIFIER)';

/** 12.9: what an account build collects, linked to the person, for the app's function only, never for tracking. */
export const COLLECTED_TYPES = ['EmailAddress', 'UserID', 'Name'].map((t) => `NSPrivacyCollectedDataType${t}`);
// the build setting that names the manifest an account build leaves out (Config/Accounts.default.xcconfig leaves out the generated one instead)
const COMMITTED_PRIVACY = '*/Shared/PrivacyInfo.xcprivacy';

/** The committed manifest with the collected types of 12.9 declared; everything else is unchanged. */
export function accountPrivacyManifest(committed) {
  const empty = /(<key>NSPrivacyCollectedDataTypes<\/key>\s*)<array\/>/;
  if (!empty.test(committed ?? '')) throw new Error('the committed privacy manifest has no empty list of collected data types to fill in');
  const entry = (type) => [
    '\t\t<dict>',
    '\t\t\t<key>NSPrivacyCollectedDataType</key>', `\t\t\t<string>${type}</string>`,
    '\t\t\t<key>NSPrivacyCollectedDataTypeLinked</key>', '\t\t\t<true/>',
    '\t\t\t<key>NSPrivacyCollectedDataTypeTracking</key>', '\t\t\t<false/>',
    '\t\t\t<key>NSPrivacyCollectedDataTypePurposes</key>', '\t\t\t<array>', '\t\t\t\t<string>NSPrivacyCollectedDataTypePurposeAppFunctionality</string>', '\t\t\t</array>',
    '\t\t</dict>',
  ].join('\n');
  return committed.replace(empty, (_, key) => `${key}<array>\n${COLLECTED_TYPES.map(entry).join('\n')}\n\t</array>`);
}

const xcValue = (v) => {
  const s = String(v ?? '');
  // an xcconfig value is one line, and `//` would start a comment: none of the public values has either, and anything that does is refused here, never written
  if (/[\n\r]/.test(s) || s.includes('//')) throw new Error('a value cannot be written to an xcconfig file');
  return s;
};

/** Adds the private Keychain group first (so the account's session sits in a group no extension has) and, for `apple`, the Sign in with Apple entitlement. */
export function entitlementsCopy(committed, { privateGroup, apple }) {
  let out = committed;
  if (privateGroup) {
    const re = /(<key>keychain-access-groups<\/key>\s*<array>\s*)/;
    if (!re.test(out)) throw new Error('the committed entitlements have no keychain-access-groups to put the private group in');
    if (!out.includes(`<string>${PRIVATE_GROUP}</string>`)) out = out.replace(re, `$1<string>${PRIVATE_GROUP}</string>\n\t\t`);
  }
  if (apple && !out.includes(APPLE_ENTITLEMENT)) {
    out = out.replace(/<\/dict>\s*<\/plist>/, `\t<key>${APPLE_ENTITLEMENT}</key>\n\t<array>\n\t\t<string>Default</string>\n\t</array>\n</dict>\n</plist>`);
  }
  return out;
}

/** What to write for one configuration: the xcconfig text and the files under Config/Generated (relative path to text). Pure. */
export function buildFiles(config, { appEntitlements, controllerEntitlements, privacyManifest }) {
  const guide = emitFor(config, 'ios-guide');
  const controller = emitFor(config, 'ios-controller');
  const lines = [
    '// Generated by scripts/native/ios-accounts.mjs from config/accounts.json. Never committed (docs/ACCOUNTS-SPEC.md 6.3). Public values only.',
  ];
  const generated = {};
  for (const [pre, app, committed, genName, genVar, privacyDir, privacyVar] of [
    ['GUIDE', guide, appEntitlements, 'App.entitlements', 'UPDRAFT_APP_ENTITLEMENTS', 'Guide', 'UPDRAFT_APP_PRIVACY_EXCLUDED'],
    ['CONTROLLER', controller, controllerEntitlements, 'Controller.entitlements', 'UPDRAFT_CONTROLLER_ENTITLEMENTS', 'Controller', 'UPDRAFT_CONTROLLER_PRIVACY_EXCLUDED'],
  ]) {
    if (!app.configured) continue;
    const apple = app.apple === true;
    lines.push(
      `UPDRAFT_ACCOUNT_${pre}_PROJECT_ID = ${xcValue(app.projectId)}`,
      `UPDRAFT_ACCOUNT_${pre}_API_KEY = ${xcValue(app.apiKey)}`,
      `UPDRAFT_ACCOUNT_${pre}_REQUIRE_SIGN_IN = ${app.requireSignIn ? 'YES' : ''}`,
      `UPDRAFT_ACCOUNT_${pre}_GOOGLE_CLIENT_ID = ${xcValue(app.googleClientId ?? '')}`,
      `UPDRAFT_ACCOUNT_${pre}_APPLE = ${apple ? 'YES' : ''}`,
      `UPDRAFT_ACCOUNT_${pre}_KEYCHAIN_GROUP = ${PRIVATE_GROUP}`,
      `${privacyVar} = ${COMMITTED_PRIVACY}`,
    );
    // the guide needs its private Keychain group whenever accounts are on (its committed file has only the group the share extension reads); the controller's first group is already private
    const needsCopy = pre === 'GUIDE' || apple;
    if (needsCopy) {
      generated[genName] = entitlementsCopy(committed, { privateGroup: pre === 'GUIDE', apple });
      lines.push(`${genVar} = Config/Generated/${genName}`);
    }
    generated[`Privacy/${privacyDir}/PrivacyInfo.xcprivacy`] = accountPrivacyManifest(privacyManifest);
  }
  return { xcconfig: `${lines.join('\n')}\n`, generated, any: lines.length > 1 };
}

async function main(argv) {
  const args = argv.slice(2);
  const opt = (n) => args.find((a) => a.startsWith(`--${n}=`))?.slice(n.length + 3);
  const known = (a) => ['--check', '--print'].includes(a) || a.startsWith('--config=') || a.startsWith('--ios=');
  const stray = args.find((a) => !known(a));
  if (stray) { process.stderr.write(`unknown argument "${stray.slice(0, 40)}"\n`); return 2; }
  const ios = path.resolve(opt('ios') ?? path.join(ROOT, 'ios'));
  const r = await loadAccountsConfig({ configPath: opt('config') ?? null });
  for (const w of r.warnings) process.stderr.write(`warning: ${w}\n`);
  if (!r.ok) { for (const e of r.errors) process.stderr.write(`error: ${e}\n`); return 1; }
  const read = (rel) => readFile(path.join(ios, rel), 'utf8');
  const built = r.configured
    ? buildFiles(r.config, { appEntitlements: await read('Config/App.entitlements'), controllerEntitlements: await read('Config/Controller.entitlements'), privacyManifest: await read('Shared/PrivacyInfo.xcprivacy') })
    : { xcconfig: '', generated: {}, any: false };
  if (args.includes('--check')) { process.stderr.write(built.any ? 'ios accounts: valid\n' : 'ios accounts: nothing to build (accounts are off for both apps)\n'); return 0; }
  if (args.includes('--print')) { process.stdout.write(built.xcconfig); return 0; }
  const target = path.join(ios, 'Config/Accounts.xcconfig'), genDir = path.join(ios, 'Config/Generated');
  await rm(target, { force: true });
  await rm(genDir, { recursive: true, force: true });
  if (!built.any) { process.stderr.write('ios accounts: no account values written (accounts are off)\n'); return 0; }
  await writeFile(target, built.xcconfig, { mode: 0o600 });
  await mkdir(genDir, { recursive: true });
  for (const [n, text] of Object.entries(built.generated)) {
    await mkdir(path.dirname(path.join(genDir, n)), { recursive: true });
    await writeFile(path.join(genDir, n), text);
  }
  process.stderr.write(`ios accounts: wrote ${path.relative(ROOT, target)} and ${Object.keys(built.generated).length} generated file(s); run xcodegen generate now\n`);
  return 0;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main(process.argv).then((c) => { process.exitCode = c; }, () => { process.stderr.write('ios-accounts: internal error\n'); process.exitCode = 1; });
}
