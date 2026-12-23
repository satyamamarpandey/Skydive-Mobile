// Checks the iOS skeleton without a Mac (docs/NATIVE-APPS-SPEC.md 12.2, phase I0). Offline and fast (reads about 20 small files).
//
//   node scripts/native/ios-validate.mjs            print each check, exit 1 if one fails
//
// The seven checks:
//   1 paths      every path ios/project.yml refers to exists (sources, Info.plist, entitlements, local packages)
//   2 graph      every dependency and scheme entry names a target or package that project.yml defines; no cycles
//   3 identity   one App Group in every entitlements file; the Keychain group in the app and the share extension; every
//                bundle id derives from UPDRAFT_BUNDLE_ID; extension plists name their extension point; purpose strings exist
//   4 privacy    PrivacyInfo.xcprivacy is built into every shipped bundle, declares no tracking and no collected data, and is the only
//                manifest any target takes as a source; an account build's manifest is copied over it by a post-build script
//   5 workflow   .github/workflows/ios.yml is self-consistent: macOS runner, read-only token, every action pinned by a full
//                commit SHA, runs xcodegen and xcodebuild test and swift test, and names scripts and folders that exist
//   6 submission the guide app is submittable on its own (phase I9): the submission pages exist and quote the purpose strings,
//                no Bluetooth or controller pieces (GateKit, BridgeKit, ControllerKit, CoreBluetooth, bluetooth modes) in the shipped targets; the test bundle may have them, App Transport Security relaxed only for local networking,
//                the iOS section of the device checklist exists
//   7 workflows  every workflow in .github/workflows passes a strict YAML check (the rules GitHub's parser enforces, such as no unquoted ": " in a plain scalar) and has the structure GitHub requires

import { readFile, readdir, access } from 'node:fs/promises';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseYaml, lintYamlStrict } from './lib/mini-yaml.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const IOS = path.join(ROOT, 'ios');

const exists = (p) => access(p).then(() => true, () => false);

// The committed defaults of the account build settings (docs/ACCOUNTS-SPEC 6.3): project.yml names the entitlements files through them, so that a build
// configured for Sign in with Apple can point at a generated copy while the committed files stay free of the entitlement. Read here the way Xcode would with no
// Accounts.xcconfig present.
export function xcconfigDefaults(file = path.join(IOS, 'Config/Accounts.default.xcconfig')) {
  const vars = {};
  let text = '';
  try { text = readFileSync(file, 'utf8'); } catch { return vars; }
  for (const line of text.split('\n')) {
    const m = /^\s*([A-Z][A-Z0-9_]*)\s*=\s*(.*?)\s*$/.exec(line.replace(/\/\/.*$/, ''));
    if (m) vars[m[1]] = m[2];
  }
  return vars;
}
/** `$(NAME)` replaced by the committed default; anything else is returned as it is. */
export function resolveSetting(value, vars = xcconfigDefaults()) {
  return typeof value === 'string' ? value.replace(/\$\((\w+)\)/g, (m, k) => (k in vars ? vars[k] : m)) : value;
}
const read = (p) => readFile(p, 'utf8');

// A property list as a flat view: the text between <key>NAME</key> and the next element, enough for the checks below.
function plistString(xml, key) {
  const m = new RegExp(`<key>${key.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}</key>\\s*<string>([\\s\\S]*?)</string>`).exec(xml);
  return m ? m[1] : null;
}
function plistStrings(xml, key) {
  const m = new RegExp(`<key>${key.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}</key>\\s*<array>([\\s\\S]*?)</array>`).exec(xml);
  return m ? [...m[1].matchAll(/<string>([\s\S]*?)<\/string>/g)].map((x) => x[1]) : null;
}
const hasKey = (xml, key) => xml.includes(`<key>${key}</key>`);

export async function loadProject() {
  return parseYaml(await read(path.join(IOS, 'project.yml')));
}

/** Every path project.yml mentions, relative to ios/. */
export function referencedPaths(project) {
  const out = [];
  for (const [name, p] of Object.entries(project.packages ?? {})) if (p.path) out.push({ what: `package ${name}`, rel: p.path });
  for (const [name, t] of Object.entries(project.targets ?? {})) {
    for (const s of t.sources ?? []) out.push({ what: `${name} source`, rel: typeof s === 'string' ? s : s.path });
    const b = t.settings?.base ?? {};
    for (const k of ['INFOPLIST_FILE', 'CODE_SIGN_ENTITLEMENTS']) if (b[k]) out.push({ what: `${name} ${k}`, rel: resolveSetting(b[k]) });
  }
  return out;
}

export async function check1(project) {
  const problems = [];
  const refs = referencedPaths(project);
  for (const r of refs) if (!(await exists(path.join(IOS, r.rel)))) problems.push(`${r.what}: ios/${r.rel} does not exist`);
  if (refs.length < 15) problems.push(`only ${refs.length} paths found in project.yml; the file may have lost its targets`);
  for (const [name, p] of Object.entries(project.packages ?? {})) {
    const pkg = path.join(IOS, p.path, 'Package.swift');
    if (!(await exists(pkg))) problems.push(`package ${name}: ${p.path}/Package.swift is missing`);
  }
  return problems;
}

export function check2(project) {
  const problems = [];
  const targets = Object.keys(project.targets ?? {});
  const packages = new Set(Object.keys(project.packages ?? {}));
  const edges = new Map();
  for (const [name, t] of Object.entries(project.targets ?? {})) {
    edges.set(name, []);
    for (const d of t.dependencies ?? []) {
      if (d.target) {
        if (!targets.includes(d.target)) problems.push(`${name} depends on target ${d.target}, which is not defined`);
        edges.get(name).push(d.target);
      } else if (d.package) {
        if (!packages.has(d.package)) problems.push(`${name} depends on package ${d.package}, which is not declared under packages`);
      } else if (!d.sdk) problems.push(`${name} has a dependency that is not a target, package or sdk: ${JSON.stringify(d)}`);
    }
  }
  const seen = new Map();
  const visit = (n, stack) => {
    if (seen.get(n) === 2) return;
    if (seen.get(n) === 1) { problems.push(`dependency cycle: ${[...stack, n].join(' -> ')}`); return; }
    seen.set(n, 1);
    for (const m of edges.get(n) ?? []) visit(m, [...stack, n]);
    seen.set(n, 2);
  };
  for (const n of targets) visit(n, []);
  for (const [sname, s] of Object.entries(project.schemes ?? {})) {
    for (const t of Object.keys(s.build?.targets ?? {})) if (!targets.includes(t)) problems.push(`scheme ${sname} builds ${t}, which is not a target`);
    for (const t of s.test?.targets ?? []) if (!targets.includes(typeof t === 'string' ? t : t.name)) problems.push(`scheme ${sname} tests ${t}, which is not a target`);
  }
  const need = ['Updraft', 'UpdraftBroadcast', 'UpdraftShare', 'UpdraftWidgets'];
  for (const n of need) if (!targets.includes(n)) problems.push(`target ${n} is missing (spec 8.2)`);
  const app = project.targets?.Updraft;
  for (const n of need.slice(1)) if (!(app?.dependencies ?? []).some((d) => d.target === n)) problems.push(`the app does not embed ${n}`);
  return problems;
}

export async function check3(project) {
  const problems = [];
  const idVar = '$(UPDRAFT_BUNDLE_ID)';
  if (!project.settings?.base?.UPDRAFT_BUNDLE_ID) problems.push('settings.base.UPDRAFT_BUNDLE_ID is not set');
  const group = `group.${idVar}.guide`;
  const keychain = `$(AppIdentifierPrefix)${idVar}.shared`;
  const shipped = ['Updraft', 'UpdraftBroadcast', 'UpdraftShare', 'UpdraftWidgets'];
  for (const name of shipped) {
    const b = project.targets?.[name]?.settings?.base ?? {};
    if (!String(b.PRODUCT_BUNDLE_IDENTIFIER ?? '').startsWith(idVar)) problems.push(`${name}: PRODUCT_BUNDLE_IDENTIFIER must start with ${idVar}`);
    const entRel = resolveSetting(b.CODE_SIGN_ENTITLEMENTS);
    const ent = entRel && (await exists(path.join(IOS, entRel))) ? await read(path.join(IOS, entRel)) : null;
    if (ent === null) { problems.push(`${name}: no entitlements file`); continue; }
    const groups = plistStrings(ent, 'com.apple.security.application-groups');
    if (!groups || groups.length !== 1 || groups[0] !== group) problems.push(`${name}: the App Group must be exactly ${group}, found ${JSON.stringify(groups)}`);
    const kc = plistStrings(ent, 'keychain-access-groups');
    const wantsKeychain = name === 'Updraft' || name === 'UpdraftShare';
    if (wantsKeychain && (!kc || kc.length !== 1 || kc[0] !== keychain)) problems.push(`${name}: the Keychain group must be exactly ${keychain}, found ${JSON.stringify(kc)}`);
    if (!wantsKeychain && kc) problems.push(`${name}: must not have the Keychain group (only the app and the share extension read the key)`);
    const infoRel = b.INFOPLIST_FILE;
    const info = infoRel && (await exists(path.join(IOS, infoRel))) ? await read(path.join(IOS, infoRel)) : null;
    if (info === null) { problems.push(`${name}: no Info.plist`); continue; }
    if (plistString(info, 'UpdraftAppGroup') !== group) problems.push(`${name}: Info.plist UpdraftAppGroup must be ${group}`);
    if (name === 'Updraft') {
      for (const k of ['NSMicrophoneUsageDescription', 'NSSpeechRecognitionUsageDescription']) {
        const v = plistString(info, k);
        if (!v || v.trim().length < 40) problems.push(`Updraft: ${k} is missing or too short to explain the purpose`);
      }
      if (hasKey(info, 'NSBluetoothAlwaysUsageDescription')) problems.push('Updraft: Bluetooth purpose string before phase I12 (spec 8.2)');
      if (!(plistStrings(info, 'UIBackgroundModes') ?? []).includes('audio')) problems.push('Updraft: UIBackgroundModes must contain audio');
      if (!/<key>NSSupportsLiveActivities<\/key>\s*<true\/>/.test(info)) problems.push('Updraft: NSSupportsLiveActivities must be true');
    } else {
      const point = plistString(info, 'NSExtensionPointIdentifier');
      const want = { UpdraftBroadcast: 'com.apple.broadcast-services-upload', UpdraftShare: 'com.apple.share-services', UpdraftWidgets: 'com.apple.widgetkit-extension' }[name];
      if (point !== want) problems.push(`${name}: NSExtensionPointIdentifier must be ${want}, found ${point}`);
    }
  }
  const bc = await read(path.join(IOS, 'Config/Broadcast.Info.plist')).catch(() => '');
  if (plistString(bc, 'RPBroadcastProcessMode') !== 'RPBroadcastProcessModeSampleBuffer') problems.push('UpdraftBroadcast: RPBroadcastProcessMode must be RPBroadcastProcessModeSampleBuffer');
  return problems;
}

export async function check4(project) {
  const problems = [];
  const xml = await read(path.join(IOS, 'Shared/PrivacyInfo.xcprivacy')).catch(() => null);
  if (xml === null) return ['ios/Shared/PrivacyInfo.xcprivacy is missing'];
  if (!/<key>NSPrivacyTracking<\/key>\s*<false\/>/.test(xml)) problems.push('NSPrivacyTracking must be false');
  if (!/<key>NSPrivacyTrackingDomains<\/key>\s*<array\/>/.test(xml)) problems.push('NSPrivacyTrackingDomains must be empty');
  if (!/<key>NSPrivacyCollectedDataTypes<\/key>\s*<array\/>/.test(xml)) problems.push('NSPrivacyCollectedDataTypes must be empty (docs/NATIVE-APPS-SPEC.md 8.2)');
  for (const m of xml.matchAll(/<key>NSPrivacyAccessedAPIType<\/key>\s*<string>([^<]+)<\/string>\s*<key>NSPrivacyAccessedAPITypeReasons<\/key>\s*<array>([\s\S]*?)<\/array>/g)) {
    if (!/<string>[A-Z0-9]{4}\.\d<\/string>/.test(m[2])) problems.push(`${m[1]}: no valid reason code`);
  }
  for (const name of ['Updraft', 'UpdraftBroadcast', 'UpdraftShare', 'UpdraftWidgets']) {
    const paths = (project.targets?.[name]?.sources ?? []).map((s) => (typeof s === 'string' ? s : s.path));
    if (!paths.some((p) => p === 'Shared' || p === 'Shared/PrivacyInfo.xcprivacy')) problems.push(`${name}: PrivacyInfo.xcprivacy is not part of the bundle`);
  }
  problems.push(...(await privacySourceProblems(project)));
  // the account variant (docs/ACCOUNTS-SPEC.md 12.9): never a source; copied over the bundled manifest after the resources, when it exists
  for (const [name, dir] of [['Updraft', 'Guide'], ['UpdraftController', 'Controller']]) {
    const t = project.targets?.[name];
    const scripts = (t?.postBuildScripts ?? []).map((s) => String(s.script ?? '').trim());
    if (!scripts.includes(accountPrivacyScript(dir))) problems.push(`${name}: no post-build script copies the account privacy manifest of ${dir} over the bundled one`);
    if (t?.settings?.base?.ENABLE_USER_SCRIPT_SANDBOXING !== 'NO') problems.push(`${name}: ENABLE_USER_SCRIPT_SANDBOXING must be NO for the privacy manifest script`);
  }
  return problems;
}

/** The one post-build script an app may use to put its account privacy manifest into the bundle. */
export function accountPrivacyScript(dir) {
  return [
    `manifest="$SRCROOT/Config/Generated/Privacy/${dir}/PrivacyInfo.xcprivacy"`,
    'if [ -f "$manifest" ]; then cp "$manifest" "$TARGET_BUILD_DIR/$UNLOCALIZED_RESOURCES_FOLDER_PATH/PrivacyInfo.xcprivacy"; fi',
  ].join('\n');
}

// Two sources that each bring a PrivacyInfo.xcprivacy make Xcode fail with "Multiple commands produce", and EXCLUDED_SOURCE_FILE_NAMES does not
// prevent it in the generated project. So a target may take one only, the committed one, whether named or found inside a source folder; no source
// may reach into or around Config/Generated/Privacy, whose files are absent from a checkout.
async function privacySourceProblems(project) {
  const problems = [];
  const name = 'PrivacyInfo.xcprivacy';
  const committed = `Shared/${name}`;
  const generatedDir = 'Config/Generated/Privacy';
  const within = (p, dir) => dir === '.' || p === dir || p.startsWith(`${dir}/`);
  const manifestsIn = async (rel) => {
    if (path.posix.basename(rel) === name) return [rel];
    const entries = await readdir(path.join(IOS, rel), { withFileTypes: true }).catch(() => []);
    const found = await Promise.all(entries.map((e) => (e.isDirectory() || e.name === name ? manifestsIn(path.posix.join(rel, e.name)) : [])));
    return found.flat();
  };
  for (const [target, t] of Object.entries(project.targets ?? {})) {
    let count = 0;
    for (const s of t.sources ?? []) {
      const rel = path.posix.normalize(typeof s === 'string' ? s : s.path).replace(/\/$/, '');
      if (within(rel, generatedDir) || within(generatedDir, rel)) { problems.push(`${target}: source ${rel} takes in a second PrivacyInfo source (${generatedDir})`); continue; }
      for (const file of await manifestsIn(rel)) {
        if (file !== committed) problems.push(`${target}: ${file} is a second PrivacyInfo source; only ${committed} may be one`);
        else count += 1;
      }
    }
    if (count > 1) problems.push(`${target}: ${committed} is a source ${count} times, a second PrivacyInfo source`);
  }
  return problems;
}

export async function check5(workflowText) {
  const problems = [];
  const file = path.join(ROOT, '.github/workflows/ios.yml');
  const text = workflowText ?? await read(file).catch(() => null);
  if (text === null) return ['.github/workflows/ios.yml is missing'];
  problems.push(...lintYamlStrict(text).map((m) => `ios.yml is not valid YAML for GitHub: ${m}`));
  const wf = parseYaml(text);
  const keys = Object.keys(wf.permissions ?? {});
  if (keys.length !== 1 || wf.permissions.contents !== 'read') problems.push('permissions must be exactly { contents: read }');
  for (const [name, job] of Object.entries(wf.jobs ?? {})) {
    if (job.permissions) problems.push(`job ${name} widens the token permissions`);
    if (!/^macos-/.test(String(job['runs-on']))) problems.push(`job ${name} must run on a macOS runner`);
    for (const s of job.steps ?? []) {
      if (s.uses && !/@[0-9a-f]{40}$/.test(s.uses)) problems.push(`action ${s.uses} is not pinned by a full commit SHA`);
    }
  }
  if (/\bpull_request_target\b/.test(text)) problems.push('pull_request_target is not allowed');
  if (/\$\{\{\s*(github\.event\.(issue|pull_request|comment|head_commit)|github\.head_ref)/.test(text)) problems.push('a workflow expression puts untrusted event text into the job');
  const runs = Object.values(wf.jobs ?? {}).flatMap((j) => (j.steps ?? []).map((s) => s.run ?? '')).join('\n');
  for (const need of ['swift test', 'xcodegen generate', 'xcodebuild test', 'scripts/native/ios-validate.mjs', 'CODE_SIGNING_ALLOWED=NO', 'shasum -a 256 -c']) {
    if (!runs.includes(need)) problems.push(`the workflow never runs: ${need}`);
  }
  for (const rel of ['scripts/native/ios-validate.mjs', 'scripts/native/ios-sync-resources.mjs', 'scripts/native/export-shared.mjs', 'scripts/native/export-golden.mjs', 'ios/project.yml', 'ios/Packages/GuideCore/Package.swift', 'ios/Packages/GateKit/Package.swift', 'ios/Packages/BridgeKit/Package.swift', 'ios/Packages/ControllerKit/Package.swift']) {
    if (runs.includes(rel) || rel === 'ios/project.yml') if (!(await exists(path.join(ROOT, rel)))) problems.push(`the workflow refers to ${rel}, which does not exist`);
  }
  const wd = Object.values(wf.jobs ?? {}).flatMap((j) => (j.steps ?? []).map((s) => s['working-directory']).filter(Boolean));
  for (const pkg of ['ios/Packages/GuideCore', 'ios/Packages/GateKit', 'ios/Packages/BridgeKit', 'ios/Packages/ControllerKit']) if (!wd.includes(pkg)) problems.push(`the workflow never runs swift test in ${pkg}`);
  for (const d of wd) if (!(await exists(path.join(ROOT, d)))) problems.push(`working-directory ${d} does not exist`);
  const triggers = JSON.stringify(wf.on ?? wf[true] ?? {});
  for (const p of ['ios/**', 'shared/golden/**', 'shared/data/**', '.github/workflows/ios.yml']) if (!triggers.includes(p)) problems.push(`the workflow does not trigger on ${p}`);
  const env = Object.values(wf.jobs ?? {}).map((j) => j.env ?? {});
  const sha = env.map((e) => e.XCODEGEN_SHA256).find(Boolean);
  if (!/^[0-9a-f]{64}$/.test(String(sha ?? ''))) problems.push('XCODEGEN_SHA256 is not a SHA-256');
  return problems;
}

// The controller (phases I10 to I16) is a later, separate submission. Its pieces may exist in the repository and be compiled and tested
// (the GateKit, BridgeKit and ControllerKit packages, the Controller/ folder in the test bundle), but the guide app, which is what is submitted first, must
// neither link nor embed them: not in the app, not in an extension, not through a dependency, not through a source folder, not through an
// import. Bluetooth is part of that: no CoreBluetooth import, no Bluetooth purpose string and no bluetooth background mode in any shipped
// target (the plists of all four are read, not just the app's).
export const SHIPPED_TARGETS = ['Updraft', 'UpdraftBroadcast', 'UpdraftShare', 'UpdraftWidgets'];
const SHIPPED_DIRS = ['App', 'Shared', 'Broadcast', 'Share', 'Widgets'];
const CONTROLLER_PACKAGES = new Set(['GateKit', 'BridgeKit', 'ControllerKit']);
// Phase I14: the controller is a SEPARATE app (own bundle id, App Group, Keychain group and extensions), so the four guide targets stay free of
// controller code. These targets, and only these, may link the controller packages and compile the controller's folders.
export const CONTROLLER_TARGETS = ['UpdraftController', 'UpdraftControllerBroadcast', 'UpdraftControllerWidgets', 'UpdraftControllerTests'];

export async function swiftImports(dir) {
  const out = [];
  const walk = async (d) => {
    for (const e of await readdir(d, { withFileTypes: true }).catch(() => [])) {
      const f = path.join(d, e.name);
      if (e.isDirectory()) await walk(f);
      else if (e.name.endsWith('.swift')) out.push({ file: path.relative(IOS, f), text: await read(f) });
    }
  };
  await walk(dir);
  return out;
}

/**
 * The real-time voice layer (docs/REALTIME-VOICE-SPEC.md, phases I-S1 to I-S3), as source rules that need no Mac:
 *   * GateKit's Stream code is pure: it names no Surface, Hands, ActionExecutor, GateToken or GatedAction, imports Foundation and GuideCore only
 *     and has no clock, timer, network or file access (R1);
 *   * ControllerKit's Voice code makes no GatedAction and no command line, and never touches the Hands (R1, R11);
 *   * nothing but the controller's own coordinator and its root view names the driver, the stream or the clause door, and the root view starts
 *     listening only from a Button: the microphone opens by a touch in Updraft's own screen, never from an intent, widget, share or notification (R6).
 * `files` are { file, text } relative to ios/.
 */
export function voiceLayerProblems(files) {
  const problems = [];
  const strip = (t) => t.replace(/\/\*[\s\S]*?\*\//g, '').replace(/\/\/.*$/gm, '');
  const bad = /\b(Surface|Hands|ActionExecutor|GateToken|GatedAction|URLSession|Timer|UserDefaults|FileManager|DispatchQueue)\b|Date\(\)|Date\.now|random|print\(/;
  for (const f of files) {
    const norm = f.file.split(path.sep).join('/');
    const text = strip(f.text);
    if (norm.startsWith('Packages/GateKit/Sources/GateKit/Stream/')) {
      const m = bad.exec(text);
      if (m) problems.push(`${norm} mentions ${m[0]}: the clause stream is pure (no screen, no hands, no clock, no I/O)`);
      if (/\bUtterance\b/.test(text)) problems.push(`${norm} names Utterance: the driver is the one door, the stream makes none`);
      for (const imp of text.match(/^\s*(@\w+\s+)?import\s+\w+/gm) ?? []) if (!/import\s+(Foundation|GuideCore)$/.test(imp.trim())) problems.push(`${norm}: ${imp.trim()}: the clause stream imports Foundation and GuideCore only`);
    }
    if (norm.startsWith('Packages/ControllerKit/Sources/ControllerKit/Voice/')) {
      const m = /\b(GatedAction|GateToken|Hands|ActorSupport|LineParser|InstantMatcher)\b|hands\.perform|@_spi/.exec(text);
      if (m) problems.push(`${norm} mentions ${m[0]}: the voice driver acts only through the clause door of the drive session`);
    }
    if (norm.startsWith('Packages/') || norm.endsWith('Tests.swift') || /^[A-Za-z]*Tests\//.test(norm)) continue;
    if (/\b(listenForCommand|ClauseDriver|runClause|ClauseStream|StreamCaption)\b/.test(text) && !['ControllerApp/DriveCoordinator.swift', 'ControllerApp/Views/ControllerRootView.swift'].includes(norm)) {
      problems.push(`${norm} names the voice layer: only the controller's coordinator and its root view may (listening opens by a touch in Updraft's own screen)`);
    }
    if (norm === 'ControllerApp/Views/ControllerRootView.swift') {
      for (const line of text.split('\n')) if (/listenForCommand\(/.test(line) && !/Button\(/.test(line)) problems.push(`${norm}: listenForCommand is called outside a Button: ${line.trim().slice(0, 80)}`);
    }
  }
  return problems;
}

async function voiceLayer() {
  const files = [];
  for (const d of ['App', 'Shared', 'Broadcast', 'Share', 'Widgets', 'Controller', 'ControllerApp', 'ControllerShared', 'ControllerBroadcast', 'ControllerWidgets']) files.push(...(await swiftImports(path.join(IOS, d))));
  files.push(...(await swiftImports(path.join(IOS, 'Packages/GateKit/Sources/GateKit/Stream'))));
  files.push(...(await swiftImports(path.join(IOS, 'Packages/ControllerKit/Sources/ControllerKit/Voice'))));
  return voiceLayerProblems(files);
}

// ---------- the optional account layer (docs/ACCOUNTS-SPEC.md, phases IA1 to IA4) ----------

/** The files that may import AccountKit or the AuthenticationServices framework: the account's own platform and view files, and the tests. */
export const ACCOUNT_FILES = new Set([
  'App/Platform/AccountEnvironment.swift', 'App/Platform/AccountKeychainStore.swift', 'App/Platform/URLSessionAuthTransport.swift', 'App/Platform/GoogleWebAuth.swift',
  'App/Platform/AppleSignIn.swift', 'App/Views/AccountView.swift', 'App/Views/AccountSignedInPanel.swift', 'App/Views/AccountWallView.swift',
]);
/** The wiring files that may name the app's account types (they hold no AccountKit import): the environments, the roots, the settings and onboarding screens, the controller's coordinator. */
export const ACCOUNT_WIRING = new Set([
  'App/AppEnvironment.swift', 'App/UpdraftApp.swift', 'App/Views/RootView.swift', 'App/Views/SettingsView.swift', 'App/Views/OnboardingView.swift',
  'ControllerApp/ControllerEnvironment.swift', 'ControllerApp/DriveCoordinator.swift', 'ControllerApp/UpdraftControllerApp.swift', 'ControllerApp/Views/ControllerRootView.swift',
]);
// The names of AccountKit itself: only the account's own files may use them. The names of the app's own account classes and views: the wiring files may too.
const ACCOUNT_KIT_NAMES = /\b(AccountKit|AccountSession|AuthLatch|AccountState|AccountConfig|AccountOutcome|AccountResult|AuthError|AuthAPI|AuthTransport|TokenStore|FederatedPurpose)\b/;
const ACCOUNT_APP_NAMES = /\b(AccountEnvironment|AccountView|AccountWallView|AccountSignedInPanel|WalledTab|AccountSettingsRow|AccountOnboardingChoices|AccountFinishLabel|AccountKeychainStore|AccountDefaultsStore|GoogleWebAuth|AppleSignIn\w*|URLSessionAuthTransport)\b/;

/**
 * Source rules for the account layer that need no Mac (T-INERT, T-ABSENT, T-LATCH scans, IA3):
 *   * AC1: nothing that acts, looks or listens names an account type: the packages GuideCore, GateKit, BridgeKit and ControllerKit, the Controller/ folder, the
 *     extensions, the shared files, the intents, the workflows, the frame provider. Only the wiring files (the environments, the roots, settings, onboarding and the
 *     controller's coordinator) name the app's account class, and only the account files import AccountKit;
 *   * only GoogleWebAuth.swift and AppleSignIn.swift import AuthenticationServices;
 *   * no open-URL handler, user-activity handler or URL scheme exists for a sign-in callback: the code arrives only in the session's completion handler (11.2 step 3);
 *   * every Swift file of the account's own views opens no link and shows nothing as Markdown (the guide's UI rules hold: the Swift tests check them too).
 * `files` are { file, text } relative to ios/.
 */
export function accountLayerProblems(files) {
  const problems = [];
  const strip = (t) => t.replace(/\/\*[\s\S]*?\*\//g, '').replace(/\/\/.*$/gm, '');
  for (const f of files) {
    const norm = f.file.split(path.sep).join('/');
    const text = strip(f.text);
    const isTest = /^(AppTests|ControllerAppTests)\//.test(norm) || /\/Tests\//.test(norm);
    if (isTest) continue;
    const inPackageSources = /^Packages\/(GuideCore|GateKit|BridgeKit|ControllerKit)\/Sources\//.test(norm);
    if (/^Packages\//.test(norm) && !inPackageSources && !/^Packages\/AccountKit\/Sources\//.test(norm)) continue;
    if (/^Packages\/AccountKit\/Sources\//.test(norm)) {
      for (const imp of text.match(/^\s*(@\w+\s+)?import\s+\w+/gm) ?? []) if (!/import\s+Foundation$/.test(imp.trim())) problems.push(`${norm}: ${imp.trim()}: AccountKit imports Foundation only`);
      continue;
    }
    const importsAccountKit = /^\s*(@\w+\s+)?import\s+AccountKit\b/m.test(text);
    const namesKit = ACCOUNT_KIT_NAMES.exec(text);
    const namesAccount = ACCOUNT_APP_NAMES.exec(text);
    if (importsAccountKit && !ACCOUNT_FILES.has(norm)) problems.push(`${norm} imports AccountKit: only the account's own platform and view files may (AC1)`);
    if (namesKit && !ACCOUNT_FILES.has(norm)) problems.push(`${norm} names ${namesKit[0]}: only the account's own files may use AccountKit's types (AC1)`);
    if (namesAccount && !ACCOUNT_FILES.has(norm) && !ACCOUNT_WIRING.has(norm)) problems.push(`${norm} names ${namesAccount[0]}: nothing that acts, looks or listens may know about accounts (AC1)`);
    if (/^\s*(@\w+\s+)?import\s+AuthenticationServices\b/m.test(text) && !['App/Platform/GoogleWebAuth.swift', 'App/Platform/AppleSignIn.swift'].includes(norm)) {
      problems.push(`${norm} imports AuthenticationServices: only GoogleWebAuth.swift and AppleSignIn.swift may (11.1)`);
    }
    if (/\b(onOpenURL|onContinueUserActivity|application\s*\(\s*_[^)]*open\s+url|scene\s*\([^)]*openURLContexts|openURLContexts|NSUserActivityTypes|handleOpenURL)\b/.test(text)) {
      problems.push(`${norm} handles an opened URL or a user activity: no sign-in callback may arrive that way (11.2 step 3, AC8)`);
    }
    if (/UIApplication\.shared\.open|\bopenURL\b|WKWebView|SFSafariViewController/.test(text) && ACCOUNT_FILES.has(norm)) problems.push(`${norm} opens a link or an embedded browser (Google refuses embedded user agents, K13)`);
  }
  return problems;
}

/** The committed build files carry no account value and no account entitlement; the Info.plists carry the keys as build settings and nothing else (T-ABSENT, 6.3). */
export function accountBuildProblems({ xcconfig, plists, entitlements, project }) {
  const problems = [];
  const assigned = {};
  for (const line of xcconfig.split('\n')) {
    const m = /^\s*([A-Z][A-Z0-9_]*)\s*=\s*(.*?)\s*$/.exec(line.replace(/\/\/.*$/, ''));
    if (m) assigned[m[1]] = m[2];
  }
  for (const k of Object.keys(assigned).filter((x) => x.startsWith('UPDRAFT_ACCOUNT_'))) if (assigned[k] !== '') problems.push(`Accounts.default.xcconfig: ${k} must be empty in the committed file`);
  const want = ['PROJECT_ID', 'API_KEY', 'REQUIRE_SIGN_IN', 'GOOGLE_CLIENT_ID', 'APPLE', 'KEYCHAIN_GROUP'].flatMap((k) => [`GUIDE_${k}`, `CONTROLLER_${k}`]);
  for (const k of want) if (!(`UPDRAFT_ACCOUNT_${k}` in assigned)) problems.push(`Accounts.default.xcconfig does not define UPDRAFT_ACCOUNT_${k}`);
  if (assigned.UPDRAFT_APP_ENTITLEMENTS !== 'Config/App.entitlements') problems.push('Accounts.default.xcconfig: UPDRAFT_APP_ENTITLEMENTS must be the committed Config/App.entitlements');
  if (assigned.UPDRAFT_CONTROLLER_ENTITLEMENTS !== 'Config/Controller.entitlements') problems.push('Accounts.default.xcconfig: UPDRAFT_CONTROLLER_ENTITLEMENTS must be the committed Config/Controller.entitlements');
  if (!/^#include\?\s+"Accounts\.xcconfig"\s*$/m.test(xcconfig)) problems.push('Accounts.default.xcconfig must end by including Accounts.xcconfig optionally (#include?)');
  for (const [name, text] of Object.entries(plists)) {
    const has = ['UpdraftAccountProjectId', 'UpdraftAccountApiKey', 'UpdraftAccountGoogleClientId', 'UpdraftAccountApple', 'UpdraftAccountRequireSignIn', 'UpdraftAccountKeychainGroup'].filter((k) => hasKey(text, k));
    const isApp = name === 'App.Info.plist' || name === 'Controller.Info.plist';
    if (!isApp && has.length) problems.push(`${name}: only the two apps carry account keys, found ${has.join(', ')} (the extensions have no account code)`);
    if (isApp) {
      if (has.length !== 6) problems.push(`${name}: the account keys must all be present (${has.length} of 6)`);
      for (const k of has) {
        const v = plistString(text, k);
        if (!/^\$\(UPDRAFT_ACCOUNT_[A-Z_]+\)$/.test(v ?? '')) problems.push(`${name}: ${k} must be a build setting ($(UPDRAFT_ACCOUNT_...)), never a value in the committed file`);
      }
    }
    if (hasKey(text, 'CFBundleURLTypes') || hasKey(text, 'LSApplicationQueriesSchemes')) problems.push(`${name}: no URL scheme: a sign-in callback has no entry point but the session's completion handler (11.2 step 3)`);
  }
  for (const [name, text] of Object.entries(entitlements)) {
    if (/com\.apple\.developer\.applesignin/.test(text)) problems.push(`${name}: the committed entitlements must not carry Sign in with Apple; the account script adds it to a generated copy (6.3)`);
    if (/Config\/Generated/.test(text)) problems.push(`${name} refers to a generated file`);
  }
  const g = entitlements['App.entitlements'] ?? '';
  const groups = plistStrings(g, 'keychain-access-groups') ?? [];
  if (groups.length !== 1) problems.push(`App.entitlements: the committed guide entitlements keep exactly the shared Keychain group, found ${JSON.stringify(groups)}`);
  const accountKitLinked = Object.entries(project.targets ?? {}).filter(([, t]) => (t.dependencies ?? []).some((d) => d.package === 'AccountKit')).map(([n]) => n).sort();
  const wantLinked = ['Updraft', 'UpdraftController', 'UpdraftTests'];
  if (JSON.stringify(accountKitLinked) !== JSON.stringify(wantLinked)) problems.push(`AccountKit is linked by exactly ${wantLinked.join(', ')} (never an extension); found ${accountKitLinked.join(', ')}`);
  const cf = project.configFiles ?? {};
  if (cf.Debug !== 'Config/Accounts.default.xcconfig' || cf.Release !== 'Config/Accounts.default.xcconfig') problems.push('project.yml configFiles must point both configurations at Config/Accounts.default.xcconfig');
  return problems;
}

async function accountLayer(project) {
  const files = [];
  for (const d of ['App', 'Shared', 'Broadcast', 'Share', 'Widgets', 'Controller', 'ControllerApp', 'ControllerShared', 'ControllerBroadcast', 'ControllerWidgets']) files.push(...(await swiftImports(path.join(IOS, d))));
  for (const p of ['GuideCore', 'GateKit', 'BridgeKit', 'ControllerKit', 'AccountKit']) files.push(...(await swiftImports(path.join(IOS, 'Packages', p, 'Sources'))));
  const problems = accountLayerProblems(files);
  const plists = {}, entitlements = {};
  const { readdir } = await import('node:fs/promises');
  for (const n of (await readdir(path.join(IOS, 'Config')))) {
    if (n.endsWith('.Info.plist')) plists[n] = await read(path.join(IOS, 'Config', n));
    if (n.endsWith('.entitlements')) entitlements[n] = await read(path.join(IOS, 'Config', n));
  }
  const xcconfig = await read(path.join(IOS, 'Config/Accounts.default.xcconfig')).catch(() => '');
  if (!xcconfig) problems.push('ios/Config/Accounts.default.xcconfig is missing');
  else problems.push(...accountBuildProblems({ xcconfig, plists, entitlements, project }));
  return problems;
}

export function controllerLeakProblems(project, files, yml, plists = []) {
  const problems = [];
  for (const p of Object.keys(project.packages ?? {})) {
    if (p !== 'GuideCore' && p !== 'AccountKit' && !CONTROLLER_PACKAGES.has(p)) problems.push(`package ${p} is not part of the guide app (only GuideCore, AccountKit, and the controller packages linked by the test target, are allowed)`);
  }
  for (const [name, t] of Object.entries(project.targets ?? {})) {
    const shipped = SHIPPED_TARGETS.includes(name);
    for (const d of t.dependencies ?? []) {
      if (shipped && d.package && CONTROLLER_PACKAGES.has(d.package)) problems.push(`${name} links the controller package ${d.package}: only the test target may until the controller is submitted`);
      if (d.sdk && /bluetooth/i.test(d.sdk)) problems.push(`${name} links ${d.sdk}`);
      if (shipped && d.target && CONTROLLER_TARGETS.includes(d.target)) problems.push(`${name} depends on the controller target ${d.target}`);
    }
    for (const src of t.sources ?? []) {
      const sp = typeof src === 'string' ? src : src.path;
      if (shipped && /^Controller[A-Za-z]*(\/|$)/.test(sp)) problems.push(`${name} compiles ${sp}: the controller's code is in the separate controller app (UpdraftController) and the test bundle only`);
      if (shipped && /(^|\/)Packages\/(GateKit|BridgeKit|ControllerKit)(\/|$)/.test(sp)) problems.push(`${name} compiles ${sp}: a controller package is linked, never compiled in as source`);
    }
  }
  for (const f of files) {
    const top = f.file.split(path.sep)[0];
    if (!SHIPPED_DIRS.includes(top)) continue;
    if (/^\s*(@\w+\s+)?import\s+(GateKit|BridgeKit|ControllerKit|Vision|CoreBluetooth)\b/m.test(f.text)) problems.push(`${f.file} imports controller code (GateKit, BridgeKit, ControllerKit, Vision or CoreBluetooth): not in the guide app`);
  }
  for (const p of plists) {
    const modes = plistStrings(p.text, 'UIBackgroundModes') ?? [];
    for (const m of modes) if (/^bluetooth/i.test(m)) problems.push(`${p.file} declares the background mode ${m}: not in the guide app`);
    for (const k of ['NSBluetoothAlwaysUsageDescription', 'NSBluetoothPeripheralUsageDescription']) {
      if (hasKey(p.text, k)) problems.push(`${p.file} has ${k}: Bluetooth is not part of the guide app`);
    }
  }
  // BridgeKit and the Bluetooth client may be named in project.yml as a package and as a dependency of the test target (the checks above
  // read where they are linked); nothing in it may mention Bluetooth itself or the board.
  if (/bluetooth|corebluetooth|hid-bridge/i.test(yml.replace(/^\s*#.*$/gm, ''))) problems.push('project.yml mentions Bluetooth or the HID bridge');
  return problems;
}

async function controllerLeaks(project) {
  const files = [];
  for (const d of SHIPPED_DIRS) files.push(...(await swiftImports(path.join(IOS, d))));
  const plists = [];
  for (const name of SHIPPED_TARGETS) {
    const rel = project.targets?.[name]?.settings?.base?.INFOPLIST_FILE;
    if (rel && (await exists(path.join(IOS, rel)))) plists.push({ file: rel, text: await read(path.join(IOS, rel)) });
  }
  return controllerLeakProblems(project, files, await read(path.join(IOS, 'project.yml')), plists);
}

/** The controller app (phase I14): its own identity, Bluetooth purpose string and background mode, its private Keychain group, and nothing of it in the guide's files. */
export async function controllerAppProblems(project, consentCopy, files = null) {
  const problems = [];
  const idVar = '$(UPDRAFT_BUNDLE_ID)';
  const group = `group.${idVar}.controller`;
  const priv = `$(AppIdentifierPrefix)${idVar}.controller`;
  const shared = `$(AppIdentifierPrefix)${idVar}.shared`;
  const get = async (rel) => (files?.[rel] ?? (await read(path.join(IOS, rel)).catch(() => null)));
  const names = { UpdraftController: 'Config/Controller', UpdraftControllerBroadcast: 'Config/ControllerBroadcast', UpdraftControllerWidgets: 'Config/ControllerWidgets' };
  for (const [name, base] of Object.entries(names)) {
    const t = project.targets?.[name];
    if (!t) { problems.push(`controller target ${name} is missing`); continue; }
    const b = t.settings?.base ?? {};
    const suffix = { UpdraftController: '.controller', UpdraftControllerBroadcast: '.controller.broadcast', UpdraftControllerWidgets: '.controller.widgets' }[name];
    if (b.PRODUCT_BUNDLE_IDENTIFIER !== `${idVar}${suffix}`) problems.push(`${name}: PRODUCT_BUNDLE_IDENTIFIER must be ${idVar}${suffix}`);
    const info = await get(b.INFOPLIST_FILE ?? `${base}.Info.plist`), ent = await get(resolveSetting(b.CODE_SIGN_ENTITLEMENTS) ?? `${base}.entitlements`);
    if (info === null || ent === null) { problems.push(`${name}: Info.plist or entitlements missing`); continue; }
    const groups = plistStrings(ent, 'com.apple.security.application-groups');
    if (!groups || groups.length !== 1 || groups[0] !== group) problems.push(`${name}: the App Group must be exactly ${group}, found ${JSON.stringify(groups)} (the controller does not share frames with the guide app)`);
    if (plistString(info, 'UpdraftAppGroup') !== group) problems.push(`${name}: Info.plist UpdraftAppGroup must be ${group}`);
    const kc = plistStrings(ent, 'keychain-access-groups');
    if (name === 'UpdraftController') {
      // the board's pairing secret lives in the FIRST group, which only this app has (KeychainBoardSecretStore fails closed otherwise)
      if (!kc || kc[0] !== priv || kc.slice(1).some((g) => g !== shared)) problems.push(`${name}: keychain-access-groups must be [${priv}] first, then optionally ${shared}; found ${JSON.stringify(kc)}`);
      const bt = plistString(info, 'NSBluetoothAlwaysUsageDescription');
      if (!bt || bt.trim().length < 40) problems.push(`${name}: NSBluetoothAlwaysUsageDescription is missing or too short`);
      else if (!consentCopy.includes(bt)) problems.push('CONSENT-COPY.md does not quote NSBluetoothAlwaysUsageDescription exactly under its controller section');
      const modes = plistStrings(info, 'UIBackgroundModes') ?? [];
      if (JSON.stringify([...modes].sort()) !== JSON.stringify(['audio', 'bluetooth-central'])) problems.push(`${name}: UIBackgroundModes must be exactly [audio, bluetooth-central], found ${JSON.stringify(modes)}`);
      for (const k of ['NSMicrophoneUsageDescription', 'NSSpeechRecognitionUsageDescription']) if (!plistString(info, k)) problems.push(`${name}: ${k} is missing`);
      const need = ['GuideCore', 'GateKit', 'BridgeKit', 'ControllerKit'];
      for (const n of need) if (!(t.dependencies ?? []).some((d) => d.package === n)) problems.push(`${name} does not link ${n}`);
      for (const n of ['UpdraftControllerBroadcast', 'UpdraftControllerWidgets']) if (!(t.dependencies ?? []).some((d) => d.target === n)) problems.push(`${name} does not embed ${n}`);
      const srcs = (t.sources ?? []).map((x) => (typeof x === 'string' ? x : x.path));
      for (const n of ['App', 'Shared', 'Controller', 'ControllerApp', 'ControllerShared']) if (!srcs.includes(n)) problems.push(`${name} does not compile ${n}`);
      const app = (t.sources ?? []).find((x) => x.path === 'App');
      if (!(app?.excludes ?? []).includes('UpdraftApp.swift')) problems.push(`${name} must exclude App/UpdraftApp.swift (two @main entry points)`);
    } else {
      if (kc) problems.push(`${name}: must not have a Keychain group`);
      if (hasKey(info, 'NSBluetoothAlwaysUsageDescription') || (plistStrings(info, 'UIBackgroundModes') ?? []).length) problems.push(`${name}: no Bluetooth string or background mode outside the controller app`);
      const srcs = (t.sources ?? []).map((x) => (typeof x === 'string' ? x : x.path));
      if (!srcs.some((p) => p === 'Shared' || p === 'Shared/PrivacyInfo.xcprivacy')) problems.push(`${name}: PrivacyInfo.xcprivacy is not part of the bundle`);
    }
  }
  if (!project.schemes?.UpdraftController) problems.push('the UpdraftController scheme is missing');
  // nothing of the controller's identity leaks into the guide's entitlements
  for (const rel of ['Config/App.entitlements', 'Config/Broadcast.entitlements', 'Config/Share.entitlements', 'Config/Widgets.entitlements']) {
    const ent = await get(rel);
    if (ent && /\.controller/.test(ent)) problems.push(`${rel} names the controller's groups`);
  }
  return problems;
}

export async function check6(project) {
  const problems = [];
  const sub = path.join(IOS, 'submission');
  const pages = { 'README.md': 300, 'REVIEW-NOTES.md': 3000, 'PRIVACY-LABELS.md': 2000, 'CONSENT-COPY.md': 3000, 'TESTFLIGHT-CHECKLIST.md': 2000, 'LISTING.md': 800, 'ACTION-BUTTON-RECIPE.md': 1000 };
  const text = {};
  for (const [name, min] of Object.entries(pages)) {
    text[name] = await read(path.join(sub, name)).catch(() => null);
    if (text[name] === null) problems.push(`ios/submission/${name} is missing`);
    else if (text[name].length < min) problems.push(`ios/submission/${name} is too short to be complete (${text[name].length} < ${min} characters)`);
  }
  const info = await read(path.join(IOS, 'Config/App.Info.plist')).catch(() => '');
  for (const k of ['NSMicrophoneUsageDescription', 'NSSpeechRecognitionUsageDescription']) {
    const v = plistString(info, k);
    if (v && text['CONSENT-COPY.md'] && !text['CONSENT-COPY.md'].includes(v)) problems.push(`CONSENT-COPY.md does not quote ${k} exactly`);
  }
  if (!/<key>NSAppTransportSecurity<\/key>\s*<dict>\s*<key>NSAllowsLocalNetworking<\/key>\s*<true\/>\s*<\/dict>/.test(info)) problems.push('Updraft: App Transport Security must be exactly NSAllowsLocalNetworking = true (the local-server providers use http://localhost)');
  for (const k of ['NSAllowsArbitraryLoads', 'NSExceptionDomains', 'NSAllowsArbitraryLoadsInWebContent']) if (hasKey(info, k)) problems.push(`Updraft: ${k} must not be set`);
  if (!/<key>ITSAppUsesNonExemptEncryption<\/key>\s*<false\/>/.test(info)) problems.push('Updraft: ITSAppUsesNonExemptEncryption must be false (system HTTPS only)');
  for (const k of ['NSBluetoothAlwaysUsageDescription', 'NSBluetoothPeripheralUsageDescription', 'NSLocalNetworkUsageDescription', 'NSCameraUsageDescription', 'NSLocationWhenInUseUsageDescription', 'NSContactsUsageDescription', 'NSPhotoLibraryUsageDescription']) {
    if (hasKey(info, k)) problems.push(`Updraft: ${k} is not part of the guide app (a permission it does not use invites a rejection)`);
  }
  const modes = plistStrings(info, 'UIBackgroundModes') ?? [];
  if (modes.length !== 1 || modes[0] !== 'audio') problems.push(`Updraft: UIBackgroundModes must be exactly [audio], found ${JSON.stringify(modes)}`);
  const targets = Object.keys(project.targets ?? {}).sort();
  const want = ['Updraft', 'UpdraftBroadcast', 'UpdraftShare', 'UpdraftTests', 'UpdraftWidgets', ...CONTROLLER_TARGETS].sort();
  if (JSON.stringify(targets) !== JSON.stringify(want)) problems.push(`the project has exactly these targets ${want.join(', ')}; found ${targets.join(', ')}`);
  problems.push(...(await controllerLeaks(project)));
  problems.push(...(await voiceLayer()));
  problems.push(...(await accountLayer(project)));
  problems.push(...(await controllerAppProblems(project, text['CONSENT-COPY.md'] ?? '')));
  const dev = await read(path.join(ROOT, 'docs/DEVICE-TEST-CHECKLIST.md')).catch(() => '');
  if (!/^## iOS guide app/m.test(dev) || (dev.match(/^\| G\d+ \|/gm) ?? []).length < 20) problems.push('docs/DEVICE-TEST-CHECKLIST.md needs the "iOS guide app" section with at least 20 G rows');
  const priv = await read(path.join(IOS, 'Shared/PrivacyInfo.xcprivacy')).catch(() => '');
  if (/NSPrivacyAccessedAPICategoryFileTimestamp/.test(priv) && text['PRIVACY-LABELS.md'] && !/file timestamp/i.test(text['PRIVACY-LABELS.md'])) problems.push('the manifest declares file timestamps but PRIVACY-LABELS.md does not explain why');
  return problems;
}

/**
 * Every workflow, as GitHub reads it. The text must pass the strict YAML check (no unquoted ": ", no duplicate keys, no tabs),
 * then the structure must be one GitHub accepts: an `on`, jobs with `runs-on` and steps, each step either `uses` or `run`,
 * `needs` naming a job that exists, step ids unique within a job.
 */
export function workflowProblems(text, file = 'workflow') {
  const problems = lintYamlStrict(text).map((m) => `${file}: ${m}`);
  let wf;
  try { wf = parseYaml(text); } catch (e) { return [...problems, `${file}: ${e.message}`]; }
  if (!wf || typeof wf !== 'object') return [...problems, `${file}: not a mapping`];
  if (!wf.name) problems.push(`${file}: no name`);
  if (!('on' in wf)) problems.push(`${file}: no "on" trigger`);
  const jobs = wf.jobs ?? {};
  if (!Object.keys(jobs).length) problems.push(`${file}: no jobs`);
  for (const [id, job] of Object.entries(jobs)) {
    if (!job || typeof job !== 'object') { problems.push(`${file}: job ${id} is not a mapping`); continue; }
    if (!job['runs-on'] && !job.uses) problems.push(`${file}: job ${id} has no runs-on`);
    if (!Array.isArray(job.steps) && !job.uses) problems.push(`${file}: job ${id} has no steps`);
    for (const need of [].concat(job.needs ?? [])) if (!(need in jobs)) problems.push(`${file}: job ${id} needs ${need}, which does not exist`);
    const ids = new Set();
    for (const [i, s] of (job.steps ?? []).entries()) {
      if (!s || typeof s !== 'object') { problems.push(`${file}: job ${id} step ${i + 1} is not a mapping`); continue; }
      if (!!s.uses === !!s.run) problems.push(`${file}: job ${id} step ${i + 1} must have exactly one of uses and run`);
      if (s.id) { if (ids.has(s.id)) problems.push(`${file}: job ${id} repeats step id ${s.id}`); ids.add(s.id); }
    }
  }
  return problems;
}

export async function check7() {
  const { readdir } = await import('node:fs/promises');
  const dir = path.join(ROOT, '.github/workflows');
  const files = (await readdir(dir)).filter((f) => /\.ya?ml$/.test(f)).sort();
  const problems = [];
  if (!files.length) problems.push('no workflows found');
  for (const f of files) problems.push(...workflowProblems(await read(path.join(dir, f)), f));
  return problems;
}

export async function validate() {
  const project = await loadProject();
  return [
    { name: '1 paths: every path in project.yml exists', problems: await check1(project) },
    { name: '2 graph: dependencies and schemes resolve', problems: check2(project) },
    { name: '3 identity: App Group, Keychain group, bundle ids, purpose strings, extension points', problems: await check3(project) },
    { name: '4 privacy: manifest in every bundle, no tracking, no collected data', problems: await check4(project) },
    { name: '5 workflow: ios.yml is pinned, read-only, and consistent with the repository', problems: await check5() },
    { name: '6 submission: the guide app is submittable on its own (pages, permissions, no controller pieces)', problems: await check6(project) },
    { name: '7 workflows: every file in .github/workflows is strict YAML (no unquoted ": ", duplicate keys, tabs) with the structure GitHub requires', problems: await check7() },
  ];
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const results = await validate();
  let bad = 0;
  for (const r of results) {
    console.log(`${r.problems.length ? 'FAIL' : 'ok  '} ${r.name}`);
    for (const p of r.problems) { console.log(`       ${p}`); bad++; }
  }
  process.exit(bad ? 1 : 0);
}
