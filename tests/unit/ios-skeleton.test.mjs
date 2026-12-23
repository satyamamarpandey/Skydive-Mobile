// The iOS skeleton (docs/NATIVE-APPS-SPEC.md phase I0): ios/project.yml, the plists, the privacy manifest and
// .github/workflows/ios.yml are checked without a Mac (scripts/native/ios-validate.mjs, seven checks). Offline and fast.
// The negative cases mutate the parsed project in memory, so each check is shown to fail when it should.

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile, mkdtemp, mkdir, writeFile, rm, readdir, cp } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { voiceLayerProblems, accountLayerProblems, accountBuildProblems, resolveSetting, xcconfigDefaults, swiftImports, validate, loadProject, check1, check2, check3, check4, check5, check6, check7, workflowProblems, referencedPaths, controllerLeakProblems, controllerAppProblems, CONTROLLER_TARGETS, accountPrivacyScript } from '../../scripts/native/ios-validate.mjs';
import { check as checkResources } from '../../scripts/native/ios-sync-resources.mjs';
import { parseYaml, lintYamlStrict } from '../../scripts/native/lib/mini-yaml.mjs';

const fresh = async () => structuredClone(await loadProject());

test('ios validate: the seven checks pass on the committed project', async () => {
  const results = await validate();
  assert.equal(results.length, 7);
  for (const r of results) assert.deepEqual(r.problems, [], r.name);
});

test('ios validate check 1: a missing source path, Info.plist or entitlements file is reported', async () => {
  const p = await fresh();
  assert.ok(referencedPaths(p).length >= 15);
  p.targets.Updraft.sources.push({ path: 'Nope' });
  p.targets.UpdraftShare.settings.base.INFOPLIST_FILE = 'Config/Missing.plist';
  p.targets.UpdraftWidgets.settings.base.CODE_SIGN_ENTITLEMENTS = 'Config/Missing.entitlements';
  const problems = await check1(p);
  assert.equal(problems.length, 3, problems.join('\n'));
});

test('ios validate check 2: an unknown dependency, an unknown scheme target and a cycle are reported', async () => {
  const p = await fresh();
  p.targets.UpdraftShare.dependencies.push({ target: 'Ghost' }, { package: 'NotDeclared' });
  p.schemes.Updraft.build.targets.Phantom = 'all';
  assert.equal(check2(p).length, 3);
  const q = await fresh();
  q.targets.UpdraftBroadcast.dependencies = [{ target: 'Updraft' }];
  assert.ok(check2(q).some((m) => m.includes('cycle')));
  const r = await fresh();
  r.targets.Updraft.dependencies = r.targets.Updraft.dependencies.filter((d) => d.target !== 'UpdraftShare');
  assert.ok(check2(r).some((m) => m.includes('does not embed UpdraftShare')));
});

test('ios validate check 3: bundle id, App Group, Keychain group and purpose strings are enforced', async () => {
  const p = await fresh();
  p.targets.UpdraftBroadcast.settings.base.PRODUCT_BUNDLE_IDENTIFIER = 'com.other.broadcast';
  p.targets.UpdraftWidgets.settings.base.CODE_SIGN_ENTITLEMENTS = 'Config/Share.entitlements'; // the widgets must not carry the Keychain group
  const problems = await check3(p);
  assert.ok(problems.some((m) => m.includes('UpdraftBroadcast: PRODUCT_BUNDLE_IDENTIFIER')), problems.join('\n'));
  assert.ok(problems.some((m) => m.includes('UpdraftWidgets: must not have the Keychain group')), problems.join('\n'));
});

test('ios validate check 4: a bundle without the privacy manifest is reported', async () => {
  const p = await fresh();
  p.targets.UpdraftShare.sources = [{ path: 'Share' }];
  const problems = await check4(p);
  assert.deepEqual(problems, ['UpdraftShare: PrivacyInfo.xcprivacy is not part of the bundle']);
});

test('ios validate check 6: a missing page, a controller piece, a stray permission or a loosened ATS is reported', async () => {
  assert.deepEqual(await check6(await fresh()), []);
  const p = await fresh();
  p.targets.UpdraftBridge = { type: 'framework' };
  p.packages.Mystery = { path: 'Packages/Mystery' };
  const problems = await check6(p);
  assert.ok(problems.some((m) => m.includes('exactly these targets')), problems.join('\n'));
  assert.ok(problems.some((m) => m.includes('package Mystery')), problems.join('\n'));
});

test('ios validate check 6: GateKit may sit in the repository and in the test bundle, never in the guide app', async () => {
  const project = await fresh();
  assert.ok(project.packages.GateKit, 'GateKit is registered');
  assert.ok(project.targets.UpdraftTests.dependencies.some((d) => d.package === 'GateKit'));
  assert.deepEqual(controllerLeakProblems(project, [], ''), []);
  for (const shipped of ['Updraft', 'UpdraftBroadcast', 'UpdraftShare', 'UpdraftWidgets']) {
    const p = await fresh();
    p.targets[shipped].dependencies = [...(p.targets[shipped].dependencies ?? []), { package: 'GateKit' }];
    assert.ok(controllerLeakProblems(p, [], '').some((m) => m.includes(`${shipped} links the controller package GateKit`)), shipped);
    const q = await fresh();
    q.targets[shipped].sources = [...q.targets[shipped].sources, { path: 'Controller' }];
    assert.ok(controllerLeakProblems(q, [], '').some((m) => m.includes(`${shipped} compiles Controller`)), shipped);
  }
  const leak = [{ file: 'App/Views/X.swift', text: 'import SwiftUI\nimport Vision\n' }, { file: 'Broadcast/SampleHandler.swift', text: 'import GateKit\n' }, { file: 'Controller/VisionOcrReader.swift', text: 'import Vision\n' }];
  const found = controllerLeakProblems(await fresh(), leak, '');
  assert.equal(found.length, 2, found.join('\n'));
  assert.ok(controllerLeakProblems(await fresh(), [], 'x: CoreBluetooth').some((m) => m.includes('Bluetooth')));
});

test('ios validate check 6: BridgeKit may sit in the repository and in the test bundle, never in the guide app (phase I12)', async () => {
  const project = await fresh();
  assert.ok(project.packages.BridgeKit, 'BridgeKit is registered');
  assert.ok(project.targets.UpdraftTests.dependencies.some((d) => d.package === 'BridgeKit'), 'the test bundle links it');
  for (const [name, t] of Object.entries(project.targets)) {
    if (!['UpdraftTests', ...CONTROLLER_TARGETS].includes(name)) assert.ok(!(t.dependencies ?? []).some((d) => d.package === 'BridgeKit'), `${name} must not link BridgeKit`);
  }
  assert.deepEqual(controllerLeakProblems(project, [], ''), []);
  assert.deepEqual(await check6(project), []);
  for (const shipped of ['Updraft', 'UpdraftBroadcast', 'UpdraftShare', 'UpdraftWidgets']) {
    const p = await fresh();
    p.targets[shipped].dependencies = [...(p.targets[shipped].dependencies ?? []), { package: 'BridgeKit' }];
    assert.ok(controllerLeakProblems(p, [], '').some((m) => m.includes(`${shipped} links the controller package BridgeKit`)), shipped);
    const q = await fresh();
    q.targets[shipped].sources = [...q.targets[shipped].sources, { path: 'Packages/BridgeKit/Sources' }];
    assert.ok(controllerLeakProblems(q, [], '').some((m) => m.includes(`${shipped} compiles Packages/BridgeKit/Sources`)), shipped);
    const r = await fresh();
    r.targets[shipped].sources = [...r.targets[shipped].sources, { path: 'Controller/Bridge' }];
    assert.ok(controllerLeakProblems(r, [], '').some((m) => m.includes(`${shipped} compiles Controller/Bridge`)), shipped);
  }
});

test('ios validate check 6: no BridgeKit or CoreBluetooth import in any shipped folder, however it is spelled', async () => {
  const project = await fresh();
  const bad = (file, text) => controllerLeakProblems(project, [{ file, text }], '').length;
  assert.equal(bad('App/Platform/Ble.swift', 'import CoreBluetooth\n'), 1);
  assert.equal(bad('Shared/X.swift', 'import Foundation\n@preconcurrency import CoreBluetooth\n'), 1);
  assert.equal(bad('Widgets/W.swift', 'import SwiftUI\nimport BridgeKit\n'), 1);
  assert.equal(bad('Share/S.swift', '  import BridgeKit\n'), 1);
  assert.equal(bad('Broadcast/B.swift', 'import BridgeKit.Something\n'), 1);
  // allowed: the controller's own folders, and words that only look alike
  assert.equal(bad('Controller/Bridge/CoreBluetoothBridgeTransport.swift', 'import BridgeKit\nimport CoreBluetooth\n'), 0);
  assert.equal(bad('AppTests/BridgeControllerTests.swift', 'import BridgeKit\nimport CoreBluetooth\n'), 0);
  assert.equal(bad('App/Views/Y.swift', '// we do not import CoreBluetooth here\nimport SwiftUI\n'), 0);
  assert.equal(bad('App/Views/Z.swift', 'import SwiftUI\nlet BridgeKitNote = 1\n'), 0);
});

test('ios validate check 6: a Bluetooth background mode or purpose string in any shipped plist is reported', async () => {
  const project = await fresh();
  const plist = (body) => `<?xml version="1.0"?><plist version="1.0"><dict>${body}</dict></plist>`;
  const modes = (...m) => `<key>UIBackgroundModes</key><array>${m.map((x) => `<string>${x}</string>`).join('')}</array>`;
  const ok = [{ file: 'Config/App.Info.plist', text: plist(modes('audio')) }, { file: 'Config/Widgets.Info.plist', text: plist('') }];
  assert.deepEqual(controllerLeakProblems(project, [], '', ok), []);
  const central = controllerLeakProblems(project, [], '', [{ file: 'Config/App.Info.plist', text: plist(modes('audio', 'bluetooth-central')) }]);
  assert.ok(central.some((m) => m.includes('background mode bluetooth-central')), central.join('\n'));
  const peripheral = controllerLeakProblems(project, [], '', [{ file: 'Config/Share.Info.plist', text: plist(modes('bluetooth-peripheral')) }]);
  assert.ok(peripheral.some((m) => m.includes('Share.Info.plist declares the background mode bluetooth-peripheral')), peripheral.join('\n'));
  for (const k of ['NSBluetoothAlwaysUsageDescription', 'NSBluetoothPeripheralUsageDescription']) {
    const found = controllerLeakProblems(project, [], '', [{ file: 'Config/Broadcast.Info.plist', text: plist(`<key>${k}</key><string>x</string>`) }]);
    assert.ok(found.some((m) => m.includes(k)), k);
  }
});

test('ios validate check 6: project.yml may name BridgeKit as a package, but not Bluetooth or the board outside a comment', async () => {
  const project = await fresh();
  assert.deepEqual(controllerLeakProblems(project, [], '# the Bluetooth client is in the test bundle (CoreBluetooth)\npackages:\n  BridgeKit:\n    path: Packages/BridgeKit\n'), []);
  assert.ok(controllerLeakProblems(project, [], 'dependencies:\n  - sdk: CoreBluetooth.framework\n').some((m) => m.includes('Bluetooth')));
  assert.ok(controllerLeakProblems(project, [], 'path: ../firmware/hid-bridge\n').some((m) => m.includes('HID bridge')));
  const p = await fresh();
  p.targets.UpdraftTests.dependencies.push({ sdk: 'CoreBluetooth.framework' });
  assert.ok(controllerLeakProblems(p, [], '').some((m) => m.includes('UpdraftTests links CoreBluetooth.framework')), 'even the test bundle does not link the framework by hand: the import does it');
});

test('ios validate check 6: ControllerKit may sit in the repository and in the test bundle, never in the guide app (phase I13)', async () => {
  const project = await fresh();
  assert.ok(project.packages.ControllerKit, 'ControllerKit is registered');
  assert.ok(project.targets.UpdraftTests.dependencies.some((d) => d.package === 'ControllerKit'), 'the test bundle links it');
  for (const [name, t] of Object.entries(project.targets)) {
    if (!['UpdraftTests', ...CONTROLLER_TARGETS].includes(name)) assert.ok(!(t.dependencies ?? []).some((d) => d.package === 'ControllerKit'), `${name} must not link ControllerKit`);
  }
  assert.deepEqual(controllerLeakProblems(project, [], ''), []);
  assert.deepEqual(await check6(project), []);
  for (const shipped of ['Updraft', 'UpdraftBroadcast', 'UpdraftShare', 'UpdraftWidgets']) {
    const p = await fresh();
    p.targets[shipped].dependencies = [...(p.targets[shipped].dependencies ?? []), { package: 'ControllerKit' }];
    assert.ok(controllerLeakProblems(p, [], '').some((m) => m.includes(`${shipped} links the controller package ControllerKit`)), shipped);
    const q = await fresh();
    q.targets[shipped].sources = [...q.targets[shipped].sources, { path: 'Packages/ControllerKit/Sources' }];
    assert.ok(controllerLeakProblems(q, [], '').some((m) => m.includes(`${shipped} compiles Packages/ControllerKit/Sources`)), shipped);
    const r = await fresh();
    r.targets[shipped].sources = [...r.targets[shipped].sources, { path: 'Controller/Hands' }];
    assert.ok(controllerLeakProblems(r, [], '').some((m) => m.includes(`${shipped} compiles Controller/Hands`)), shipped);
  }
  const unknown = await fresh();
  unknown.packages.SomeOtherPackage = { path: 'Packages/SomeOtherPackage' };
  assert.ok(controllerLeakProblems(unknown, [], '').some((m) => m.includes('SomeOtherPackage')), 'only the known controller packages are allowed next to GuideCore');
});

test('ios validate check 6: no ControllerKit import in any shipped folder, and the pasteboard code stays in the test bundle', async () => {
  const project = await fresh();
  const bad = (file, text) => controllerLeakProblems(project, [{ file, text }], '').length;
  assert.equal(bad('App/Views/X.swift', 'import ControllerKit\n'), 1);
  assert.equal(bad('Shared/X.swift', 'import Foundation\n@testable import ControllerKit\n'), 1);
  assert.equal(bad('Widgets/W.swift', '  import ControllerKit.Something\n'), 1);
  assert.equal(bad('Broadcast/B.swift', 'import ControllerKit\n'), 1);
  assert.equal(bad('Controller/Hands/UIPasteboardWriter.swift', 'import ControllerKit\nimport UIKit\n'), 0);
  assert.equal(bad('AppTests/ControllerHandsTests.swift', 'import ControllerKit\n'), 0);
  assert.equal(bad('App/Views/Y.swift', '// ControllerKit is not imported here\nimport SwiftUI\nlet ControllerKitNote = 1\n'), 0);
});

test('ios validate check 5: the workflow runs the ControllerKit tests from the package folder, and a workflow without that step is reported', async () => {
  assert.deepEqual(await check5(), []);
  const wf = await readFile(new URL('../../.github/workflows/ios.yml', import.meta.url), 'utf8');
  assert.match(wf, /working-directory: ios\/Packages\/ControllerKit\n\s+run: swift test/);
  const without = wf.replace(/      - name: ControllerKit tests[^\n]*\n        working-directory: ios\/Packages\/ControllerKit\n        run: swift test\n/, '');
  assert.notEqual(without, wf);
  assert.ok((await check5(without)).some((m) => m.includes('never runs swift test in ios/Packages/ControllerKit')));
  const unpinned = wf.replace(/actions\/checkout@[0-9a-f]{40}/, 'actions/checkout@v4');
  assert.ok((await check5(unpinned)).some((m) => m.includes('not pinned by a full commit SHA')));
});

test('ios validate check 5: the workflow runs the BridgeKit tests, from the package folder, with shared/spec among its triggers', async () => {
  assert.deepEqual(await check5(), []);
  const wf = await readFile(new URL('../../.github/workflows/ios.yml', import.meta.url), 'utf8');
  assert.match(wf, /working-directory: ios\/Packages\/BridgeKit\n\s+run: swift test/);
  assert.equal((wf.match(/- 'shared\/spec\/\*\*'/g) ?? []).length, 1, 'the pull_request trigger watches the protocol and its vectors (the macOS job does not run on a push)');
  for (const line of wf.split('\n').filter((l) => /uses:/.test(l))) assert.match(line, /@[0-9a-f]{40}/, line);
});

test('ios resources: the files GuideCore reads are exact copies of shared/data', async () => {
  assert.deepEqual(await checkResources(), []);
});

test('mini yaml: the subset it reads, and it refuses what it does not know', () => {
  const y = parseYaml('a: 1 # c\nb:\n  - x: 2\n    y: [p, q]\n  - z\nc: |\n  line1\n  line2\nd: "q # not a comment"\n');
  assert.deepEqual(y, { a: '1', b: [{ x: '2', y: ['p', 'q'] }, 'z'], c: 'line1\nline2', d: 'q # not a comment' });
  assert.throws(() => parseYaml('a: {b: 1}\n'));
});

test('ios validate check 6 (phase I14): the controller is a separate app; the four guide targets stay free of it', async () => {
  const project = await fresh();
  assert.deepEqual(await check6(project), []);
  const consent = await readFile(new URL('../../ios/submission/CONSENT-COPY.md', import.meta.url), 'utf8');
  assert.deepEqual(await controllerAppProblems(project, consent), []);
  for (const shipped of ['Updraft', 'UpdraftBroadcast', 'UpdraftShare', 'UpdraftWidgets']) {
    const p = await fresh();
    p.targets[shipped].sources = [...p.targets[shipped].sources, { path: 'ControllerApp' }];
    assert.ok(controllerLeakProblems(p, [], '').some((m) => m.includes(`${shipped} compiles ControllerApp`)), shipped);
    const q = await fresh();
    q.targets[shipped].dependencies = [...(q.targets[shipped].dependencies ?? []), { target: 'UpdraftController' }];
    assert.ok(controllerLeakProblems(q, [], '').some((m) => m.includes('depends on the controller target')), shipped);
  }
});

test('ios validate check 6 (phase I14): the controller app has its own groups, the Bluetooth string and mode, and the string is quoted', async () => {
  const project = await fresh();
  const consent = await readFile(new URL('../../ios/submission/CONSENT-COPY.md', import.meta.url), 'utf8');
  assert.ok((await controllerAppProblems(project, '')).some((m) => m.includes('does not quote NSBluetoothAlwaysUsageDescription')));
  const ctl = await readFile(new URL('../../ios/Config/Controller.entitlements', import.meta.url), 'utf8');
  const swapped = ctl.replace('$(AppIdentifierPrefix)$(UPDRAFT_BUNDLE_ID).controller</string>\n\t\t<string>$(AppIdentifierPrefix)$(UPDRAFT_BUNDLE_ID).shared', '$(AppIdentifierPrefix)$(UPDRAFT_BUNDLE_ID).shared</string>\n\t\t<string>$(AppIdentifierPrefix)$(UPDRAFT_BUNDLE_ID).controller');
  assert.notEqual(swapped, ctl);
  assert.ok((await controllerAppProblems(project, consent, { 'Config/Controller.entitlements': swapped })).some((m) => m.includes('keychain-access-groups must be')));
  const info = await readFile(new URL('../../ios/Config/Controller.Info.plist', import.meta.url), 'utf8');
  const noMode = info.replace('<string>bluetooth-central</string>', '');
  assert.ok((await controllerAppProblems(project, consent, { 'Config/Controller.Info.plist': noMode })).some((m) => m.includes('UIBackgroundModes must be exactly')));
  const guideGroup = ctl.replace('.controller</string>\n\t</array>\n\t<key>keychain', '.guide</string>\n\t</array>\n\t<key>keychain');
  assert.ok((await controllerAppProblems(project, consent, { 'Config/Controller.entitlements': guideGroup })).some((m) => m.includes('App Group must be exactly')));
});

test('ios validate check 6 (phase I14): only the controller app has Bluetooth, and no guide file names the controller groups', async () => {
  const project = await fresh();
  const plist = (x) => `<plist><dict>${x}</dict></plist>`;
  const bt = plist('<key>NSBluetoothAlwaysUsageDescription</key><string>x</string>');
  assert.ok(controllerLeakProblems(project, [], '', [{ file: 'Config/Widgets.Info.plist', text: bt }]).some((m) => m.includes('Bluetooth')));
  const g = await readFile(new URL('../../ios/Config/App.entitlements', import.meta.url), 'utf8');
  assert.ok(!/\.controller/.test(g));
  for (const f of ['Config/Controller.Info.plist']) {
    const t = await readFile(new URL('../../ios/' + f, import.meta.url), 'utf8');
    assert.ok(t.includes('NSBluetoothAlwaysUsageDescription') && t.includes('bluetooth-central'));
  }
  for (const f of ['Config/App.Info.plist', 'Config/Broadcast.Info.plist', 'Config/Share.Info.plist', 'Config/Widgets.Info.plist']) {
    const t = await readFile(new URL('../../ios/' + f, import.meta.url), 'utf8');
    assert.ok(!t.includes('Bluetooth') && !t.includes('bluetooth'), f);
  }
});

test('workflow lint (check 7): the line that made ios.yml invalid is rejected, the repaired file and every workflow are accepted', async () => {
  // The line exactly as it was; rebuilt from today's file because a shallow checkout (CI) does not have the old commit.
  const { readFileSync } = await import('node:fs');
  const now = readFileSync(new URL('../../.github/workflows/ios.yml', import.meta.url), 'utf8');
  const old = now.replace('simulated pointer, board and broadcast - move planner', 'simulated pointer, board and broadcast: move planner');
  assert.notEqual(old, now, 'the repaired line is still there to break');
  assert.match(old, /name: ControllerKit tests \(swift test; the Hands over/);
  assert.ok(lintYamlStrict(old).some((m) => m.includes('": "')), 'the strict check names the unquoted ": "');
  assert.ok((await check5(old)).some((m) => m.includes('not valid YAML')), 'check 5 now fails on the old file');
  assert.deepEqual(await check7(), []);
});

test('workflow lint: unquoted ": ", tabs, duplicate keys, bad indicators and broken structure are reported; quoted forms pass', () => {
  const ok = 'name: x\non:\n  push:\n    branches: [a, b]\njobs:\n  j:\n    runs-on: ubuntu-24.04\n    steps:\n      - name: "a: b"\n        run: \'echo "x: y"\'\n      - run: |\n          key: value\n';
  assert.deepEqual(workflowProblems(ok, 'ok.yml'), []);
  const bad = (s) => workflowProblems(ok.replace('"a: b"', s), 't.yml');
  assert.ok(bad('a: b').length, 'plain a: b');
  assert.ok(bad('@x').length, 'starts with @');
  assert.ok(bad('"open').length, 'unterminated quote');
  assert.ok(bad('${{ a ? b : c }}').length, 'expression with " : "');
  assert.ok(lintYamlStrict('a: 1\na: 2\n').some((m) => m.includes('duplicate')));
  assert.ok(lintYamlStrict('a:\n\tb: 1\n').some((m) => m.includes('tab')));
  assert.ok(workflowProblems(ok.replace('    runs-on: ubuntu-24.04\n', ''), 't.yml').some((m) => m.includes('no runs-on')));
  assert.ok(workflowProblems(ok.replace("run: 'echo \"x: y\"'", 'run: echo\n        uses: a/b@c'), 't.yml').some((m) => m.includes('exactly one')));
});

test('ios validate check 6 (phases I-S1 to I-S3): the clause stream is pure, the voice driver acts only through the door, and only a touch opens listening', () => {
  const stream = (text, file = 'Packages/GateKit/Sources/GateKit/Stream/X.swift') => voiceLayerProblems([{ file, text }]);
  assert.deepEqual(stream('import Foundation\nimport GuideCore\n// Hands and Surface are named in a comment only\nstruct A {}\n'), []);
  assert.equal(stream('import Foundation\nlet h: Hands\n').length, 1, 'a Hands type');
  assert.equal(stream('import Foundation\nfunc f(_ s: Surface) {}\n').length, 1, 'a Surface type');
  assert.equal(stream('import Foundation\nlet t = GateToken(id: 1)\n').length, 1);
  assert.equal(stream('import Foundation\nimport BridgeKit\n').length, 1, 'only Foundation and GuideCore');
  assert.equal(stream('import Foundation\nlet d = Date()\n').length, 1, 'no clock of its own');
  assert.equal(stream('import Foundation\nlet u = Utterance.spoken(x)\n').length, 1, 'the stream makes no Utterance');
  const voice = (text) => voiceLayerProblems([{ file: 'Packages/ControllerKit/Sources/ControllerKit/Voice/D.swift', text }]);
  assert.deepEqual(voice('final class D { let s: DriveSession }\n'), []);
  assert.equal(voice('let a = GatedAction(x)\n').length, 1);
  assert.equal(voice('hands.perform(a)\n').length, 1);
  assert.equal(voice('let p = LineParser(o)\n').length, 1, 'the driver writes no command line');
  const app = (file, text) => voiceLayerProblems([{ file, text }]);
  assert.deepEqual(app('ControllerApp/DriveCoordinator.swift', 'func listenForCommand() { ClauseDriver() }\n'), []);
  assert.deepEqual(app('ControllerApp/Views/ControllerRootView.swift', 'Button("Speak") { drive.listenForCommand(mode: mode) }\n'), []);
  assert.equal(app('ControllerApp/Views/ControllerRootView.swift', '.onAppear { drive.listenForCommand(mode: .drive) }\n').length, 1, 'listening is never started by anything but a Button');
  for (const f of ['ControllerApp/Intents/ControllerIntents.swift', 'ControllerShared/DriveIntents.swift', 'ControllerWidgets/ControllerWidgetsBundle.swift', 'App/Views/X.swift', 'Share/ShareViewController.swift', 'ControllerApp/DriveLiveActivityController.swift']) {
    assert.equal(app(f, 'drive.listenForCommand(mode: .drive)\n').length >= 1, true, f);
    assert.equal(app(f, 'let d = ClauseDriver()\n').length, 1, f);
  }
  assert.deepEqual(app('Packages/ControllerKit/Tests/ControllerKitTests/ClauseDriverTests.swift', 'let d = ClauseDriver()\n'), [], 'tests may');
});

test('ios resources: GateKit carries the 14 stream grammars, copied from shared/data', async () => {
  const { planGateKit } = await import('../../scripts/native/ios-sync-resources.mjs');
  const plan = await planGateKit();
  const names = [...plan.keys()].filter((k) => k.startsWith('stream-grammar/')).sort();
  assert.equal(names.length, 14);
  assert.deepEqual(await checkResources(), []);
});

// ---------- the optional account layer (docs/ACCOUNTS-SPEC.md, phases IA1 to IA4) ----------

const IOS_DIR = path.resolve(path.dirname(new URL(import.meta.url).pathname), '../../ios');
const iosFile = (rel) => readFile(path.join(IOS_DIR, rel), 'utf8');

async function accountFiles() {
  const files = [];
  for (const d of ['App', 'Shared', 'Broadcast', 'Share', 'Widgets', 'Controller', 'ControllerApp', 'ControllerShared', 'ControllerBroadcast', 'ControllerWidgets']) files.push(...(await swiftImports(path.join(IOS_DIR, d))));
  for (const p of ['GuideCore', 'GateKit', 'BridgeKit', 'ControllerKit', 'AccountKit']) files.push(...(await swiftImports(path.join(IOS_DIR, 'Packages', p, 'Sources'))));
  return files;
}

test('ios accounts (AC1): the committed sources pass, and nothing that acts, looks or listens may name an account type', async () => {
  const files = await accountFiles();
  assert.ok(files.length > 150, `${files.length} Swift files read`);
  assert.deepEqual(accountLayerProblems(files), []);
  const f = (file, text) => accountLayerProblems([{ file, text }]);
  // the safety layer and every acting or looking file
  for (const file of ['Packages/GuideCore/Sources/GuideCore/Session/GuideSession.swift', 'Packages/GateKit/Sources/GateKit/Device/DeviceGate.swift', 'Packages/BridgeKit/Sources/BridgeKit/Session/BridgeSession.swift',
    'Packages/ControllerKit/Sources/ControllerKit/Drive/DriveActor.swift', 'Controller/Hands/PasteboardWriter.swift', 'Broadcast/SampleHandler.swift', 'ControllerBroadcast/SampleHandler.swift', 'Share/ShareViewController.swift',
    'Widgets/UpdraftWidgetsBundle.swift', 'ControllerApp/Intents/ControllerIntents.swift', 'ControllerApp/Workflows/FileWorkflowFiles.swift', 'ControllerApp/BroadcastFrameProvider.swift', 'App/Intents/AskUpdraftIntent.swift',
    'App/Platform/SessionCoordinator.swift', 'Shared/GuideIntents.swift']) {
    assert.equal(f(file, 'import AccountKit\nlet s: AccountSession\n').length >= 1, true, `${file} may not import AccountKit`);
    assert.equal(f(file, 'let l: AuthLatch\n').length, 1, `${file} may not name AuthLatch`);
    assert.equal(f(file, 'let e: AccountEnvironment\n').length, 1, `${file} may not name the account environment`);
    assert.deepEqual(f(file, '// AccountSession is only named in a comment\nlet a = 1\n'), [], `${file}: comments are not code`);
  }
  // the wiring files name the app's account class and nothing more; the account's own files import AccountKit
  assert.deepEqual(f('ControllerApp/DriveCoordinator.swift', 'init(account: AccountEnvironment?) {}\n'), []);
  assert.ok(f('ControllerApp/DriveCoordinator.swift', 'import AccountKit\n').length >= 1, 'the coordinator learns "an account screen opened" through two closures, not through the account module');
  assert.equal(f('ControllerApp/DriveCoordinator.swift', 'let l: AuthLatch\n').length, 1, 'the coordinator does not hold the latch itself');
  assert.deepEqual(f('App/Views/AccountView.swift', 'import AccountKit\nimport SwiftUI\nstruct AccountView {}\n'), []);
  assert.deepEqual(f('AppTests/AccountTests.swift', 'import AccountKit\n'), [], 'tests may');
  // AccountKit itself: Foundation only
  assert.equal(f('Packages/AccountKit/Sources/AccountKit/X.swift', 'import Foundation\nimport CryptoKit\n').length, 1);
  assert.deepEqual(f('Packages/AccountKit/Sources/AccountKit/X.swift', 'import Foundation\n'), []);
});

test('ios accounts (11.1, 11.2 step 3): only two files import AuthenticationServices, and no open-URL or user-activity handler or URL scheme can carry a callback', async () => {
  const f = (file, text) => accountLayerProblems([{ file, text }]);
  assert.deepEqual(f('App/Platform/GoogleWebAuth.swift', 'import AuthenticationServices\n'), []);
  assert.deepEqual(f('App/Platform/AppleSignIn.swift', 'import AuthenticationServices\n'), []);
  for (const file of ['App/Views/AccountView.swift', 'App/Platform/AccountEnvironment.swift', 'App/Views/SettingsView.swift', 'ControllerApp/DriveCoordinator.swift']) {
    assert.equal(f(file, 'import AuthenticationServices\n').length, 1, file);
  }
  for (const code of ['.onOpenURL { url in handle(url) }', 'func application(_ app: UIApplication, open url: URL, options: [UIApplication.OpenURLOptionsKey: Any] = [:]) -> Bool { true }',
    '.onContinueUserActivity("x") { _ in }', 'func scene(_ s: UIScene, openURLContexts c: Set<UIOpenURLContext>) {}']) {
    for (const file of ['App/UpdraftApp.swift', 'ControllerApp/UpdraftControllerApp.swift', 'App/Views/AccountView.swift']) assert.equal(f(file, `${code}\n`).length >= 1, true, `${file}: ${code}`);
  }
  for (const code of ['UIApplication.shared.open(url)', 'WKWebView()', 'SFSafariViewController(url: u)']) assert.equal(f('App/Views/AccountView.swift', `${code}\n`).length >= 1, true, code);
  // and the committed sources have none
  const all = await accountFiles();
  const handlers = all.filter((x) => /onOpenURL|openURLContexts|onContinueUserActivity/.test(x.text.replace(/\/\/.*$/gm, '')));
  assert.deepEqual(handlers.map((x) => x.file), []);
});

test('ios accounts (T-ABSENT, 6.3): the committed build files carry no account value, no entitlement and no URL scheme', async () => {
  const project = await fresh();
  const xcconfig = await iosFile('Config/Accounts.default.xcconfig');
  const plists = {}, entitlements = {};
  for (const n of await readdir(path.join(IOS_DIR, 'Config'))) {
    if (n.endsWith('.Info.plist')) plists[n] = await iosFile(`Config/${n}`);
    if (n.endsWith('.entitlements')) entitlements[n] = await iosFile(`Config/${n}`);
  }
  assert.ok(Object.keys(plists).length >= 7 && Object.keys(entitlements).length >= 7);
  assert.deepEqual(accountBuildProblems({ xcconfig, plists, entitlements, project }), []);
  const bad = (o) => accountBuildProblems({ xcconfig, plists, entitlements, project, ...o });
  assert.ok(bad({ xcconfig: xcconfig.replace('UPDRAFT_ACCOUNT_GUIDE_API_KEY =', 'UPDRAFT_ACCOUNT_GUIDE_API_KEY = AIzaFake') }).some((m) => m.includes('GUIDE_API_KEY must be empty')));
  assert.ok(bad({ xcconfig: xcconfig.replace('UPDRAFT_ACCOUNT_CONTROLLER_APPLE =', 'UPDRAFT_ACCOUNT_CONTROLLER_APPLE = YES') }).some((m) => m.includes('CONTROLLER_APPLE must be empty')));
  assert.ok(bad({ xcconfig: xcconfig.replace('#include? "Accounts.xcconfig"', '#include "Accounts.xcconfig"') }).some((m) => m.includes('optionally')), 'a required include would break a checkout with no accounts');
  assert.ok(bad({ xcconfig: xcconfig.replace('UPDRAFT_APP_ENTITLEMENTS = Config/App.entitlements', 'UPDRAFT_APP_ENTITLEMENTS = Config/Generated/App.entitlements') }).some((m) => m.includes('committed Config/App.entitlements')));
  assert.ok(bad({ plists: { ...plists, 'App.Info.plist': plists['App.Info.plist'].replace('$(UPDRAFT_ACCOUNT_GUIDE_PROJECT_ID)', 'my-project') } }).some((m) => m.includes('must be a build setting')));
  assert.ok(bad({ plists: { ...plists, 'Share.Info.plist': plists['Share.Info.plist'].replace('<dict>', '<dict>\n\t<key>UpdraftAccountApiKey</key>\n\t<string>x</string>') } }).some((m) => m.includes('only the two apps')), 'the extensions carry no account key');
  assert.ok(bad({ plists: { ...plists, 'App.Info.plist': plists['App.Info.plist'].replace('<dict>', '<dict>\n\t<key>CFBundleURLTypes</key>\n\t<array/>') } }).some((m) => m.includes('no URL scheme')));
  assert.ok(bad({ entitlements: { ...entitlements, 'App.entitlements': entitlements['App.entitlements'].replace('</dict>', '<key>com.apple.developer.applesignin</key><array><string>Default</string></array></dict>') } }).some((m) => m.includes('must not carry Sign in with Apple')));
  assert.ok(bad({ entitlements: { ...entitlements, 'Controller.entitlements': entitlements['Controller.entitlements'].replace('</dict>', '<key>com.apple.developer.applesignin</key><array><string>Default</string></array></dict>') } }).some((m) => m.includes('must not carry Sign in with Apple')));
  const p = await fresh();
  p.targets.UpdraftShare.dependencies.push({ package: 'AccountKit' });
  assert.ok(accountBuildProblems({ xcconfig, plists, entitlements, project: p }).some((m) => m.includes('never an extension')), 'an extension never links AccountKit');
  const q = await fresh();
  q.targets.Updraft.dependencies = q.targets.Updraft.dependencies.filter((d) => d.package !== 'AccountKit');
  assert.ok(accountBuildProblems({ xcconfig, plists, entitlements, project: q }).some((m) => m.includes('exactly')));
});

test('ios accounts: project.yml names the entitlements through the committed defaults, and the validator resolves them', async () => {
  const vars = xcconfigDefaults();
  assert.equal(vars.UPDRAFT_APP_ENTITLEMENTS, 'Config/App.entitlements');
  assert.equal(resolveSetting('$(UPDRAFT_APP_ENTITLEMENTS)', vars), 'Config/App.entitlements');
  assert.equal(resolveSetting('$(UNKNOWN)', vars), '$(UNKNOWN)');
  assert.equal(resolveSetting('Config/Share.entitlements', vars), 'Config/Share.entitlements');
  const p = await fresh();
  assert.equal(p.targets.Updraft.settings.base.CODE_SIGN_ENTITLEMENTS, '$(UPDRAFT_APP_ENTITLEMENTS)');
  assert.equal(p.targets.UpdraftController.settings.base.CODE_SIGN_ENTITLEMENTS, '$(UPDRAFT_CONTROLLER_ENTITLEMENTS)');
  // the extensions are signed with their own committed files, never the account's
  for (const n of ['UpdraftBroadcast', 'UpdraftShare', 'UpdraftWidgets', 'UpdraftControllerBroadcast', 'UpdraftControllerWidgets']) assert.ok(!/\$\(/.test(p.targets[n].settings.base.CODE_SIGN_ENTITLEMENTS), n);
  p.targets.Updraft.settings.base.CODE_SIGN_ENTITLEMENTS = '$(UPDRAFT_ELSE)';
  assert.ok((await check1(p)).some((m) => m.includes('UPDRAFT_ELSE')), 'an unknown setting is a missing path, not a pass');
});

test('ios accounts: ios-accounts.mjs writes values only for an app whose block exists, Sign in with Apple only to a generated copy, and nothing without a file', async () => {
  const { buildFiles, entitlementsCopy, APPLE_ENTITLEMENT, PRIVATE_GROUP } = await import('../../scripts/native/ios-accounts.mjs');
  const { validateAccountsConfig } = await import('../../scripts/accounts-config.mjs');
  const app = await iosFile('Config/App.entitlements'), controller = await iosFile('Config/Controller.entitlements'), privacyManifest = await iosFile('Shared/PrivacyInfo.xcprivacy');
  const raw = { schema: 1, projectId: 'updraft-fake-1', requireSignIn: false, secondFactor: 'off',
    ios: { apiKey: 'AIzaFakeKeyFakeKeyFakeKeyFakeKeyFakeKey', guide: { googleClientId: '100000000002-iosguidefake1.apps.googleusercontent.com', apple: true }, controller: { apple: true } } };
  const v = validateAccountsConfig(structuredClone(raw));
  assert.ok(v.ok, JSON.stringify(v.errors));
  const out = buildFiles(v.config, { appEntitlements: app, controllerEntitlements: controller, privacyManifest });
  assert.match(out.xcconfig, /^UPDRAFT_ACCOUNT_GUIDE_GOOGLE_CLIENT_ID = 100000000002-iosguidefake1\.apps\.googleusercontent\.com$/m);
  assert.match(out.xcconfig, /^UPDRAFT_ACCOUNT_CONTROLLER_GOOGLE_CLIENT_ID = $/m, 'email and Apple only for the controller');
  assert.match(out.xcconfig, /^UPDRAFT_ACCOUNT_GUIDE_APPLE = YES$/m);
  assert.ok(out.generated['App.entitlements'].includes(APPLE_ENTITLEMENT));
  const kc = [...out.generated['App.entitlements'].matchAll(/<string>(\$\(AppIdentifierPrefix\)[^<]*)<\/string>/g)].map((m) => m[1]);
  assert.deepEqual(kc, [PRIVATE_GROUP, '$(AppIdentifierPrefix)$(UPDRAFT_BUNDLE_ID).shared'], 'the private group first, so the account item lands in a group no extension has');
  assert.ok(!app.includes(APPLE_ENTITLEMENT) && !controller.includes(APPLE_ENTITLEMENT), 'the committed files are untouched');
  assert.ok(out.generated['Controller.entitlements'].includes(APPLE_ENTITLEMENT));
  assert.equal(entitlementsCopy(out.generated['App.entitlements'], { privateGroup: true, apple: true }), out.generated['App.entitlements'], 'idempotent');
  // an app with no block gets no value at all
  const guideOnly = structuredClone(raw); delete guideOnly.ios.controller;
  const g = buildFiles(validateAccountsConfig(guideOnly).config, { appEntitlements: app, controllerEntitlements: controller, privacyManifest });
  assert.ok(!/CONTROLLER/.test(g.xcconfig), 'the controller is built with no accounts');
  assert.deepEqual(Object.keys(g.generated), ['App.entitlements', 'Privacy/Guide/PrivacyInfo.xcprivacy']);
  // email and password only: no Apple entitlement for the controller, no copy at all
  const emailOnly = structuredClone(raw); emailOnly.ios.guide = { apple: false }; emailOnly.ios.controller = { apple: false };
  const e = buildFiles(validateAccountsConfig(emailOnly).config, { appEntitlements: app, controllerEntitlements: controller, privacyManifest });
  assert.ok(!e.generated['App.entitlements'].includes(APPLE_ENTITLEMENT)); assert.equal(e.generated['Controller.entitlements'], undefined);
  assert.match(e.xcconfig, /^UPDRAFT_ACCOUNT_GUIDE_APPLE = $/m);
  // App Review 4.8: Google without Apple never gets here
  const noApple = structuredClone(raw); noApple.ios.guide.apple = false;
  assert.equal(validateAccountsConfig(noApple).ok, false);
  assert.ok(validateAccountsConfig(noApple).errors.some((m) => m.includes('4.8')));
});

test('ios accounts: the script end to end in a scratch folder: no file writes nothing and removes what an earlier run left; a file writes the two ignored outputs', async () => {
  const { spawnSync } = await import('node:child_process');
  const script = path.resolve(IOS_DIR, '../scripts/native/ios-accounts.mjs');
  const dir = await mkdtemp(path.join(os.tmpdir(), 'ios-accounts-'));
  try {
    await mkdir(path.join(dir, 'Config'), { recursive: true });
    for (const n of ['App.entitlements', 'Controller.entitlements']) await cp(path.join(IOS_DIR, 'Config', n), path.join(dir, 'Config', n));
    await mkdir(path.join(dir, 'Shared'));
    await cp(path.join(IOS_DIR, 'Shared/PrivacyInfo.xcprivacy'), path.join(dir, 'Shared/PrivacyInfo.xcprivacy'));
    const cfg = path.join(dir, 'accounts.json');
    await writeFile(cfg, JSON.stringify({ schema: 1, projectId: 'updraft-fake-1', requireSignIn: false, secondFactor: 'off', ios: { apiKey: 'AIzaFakeKeyFakeKeyFakeKeyFakeKeyFakeKey', guide: { apple: false } } }));
    let r = spawnSync(process.execPath, [script, `--config=${cfg}`, `--ios=${dir}`], { encoding: 'utf8' });
    assert.equal(r.status, 0, r.stderr);
    assert.ok((await readFile(path.join(dir, 'Config/Accounts.xcconfig'), 'utf8')).includes('UPDRAFT_ACCOUNT_GUIDE_PROJECT_ID = updraft-fake-1'));
    assert.deepEqual((await readdir(path.join(dir, 'Config/Generated'))).sort(), ['App.entitlements', 'Privacy']);
    assert.ok((await readFile(path.join(dir, 'Config/Generated/Privacy/Guide/PrivacyInfo.xcprivacy'), 'utf8')).includes('NSPrivacyCollectedDataTypeEmailAddress'));
    assert.equal(await readFile(path.join(dir, 'Shared/PrivacyInfo.xcprivacy'), 'utf8'), await readFile(path.join(IOS_DIR, 'Shared/PrivacyInfo.xcprivacy'), 'utf8'), 'the committed manifest is not rewritten');
    // a placeholder, a secret or a missing file is refused and writes nothing new
    await writeFile(cfg, JSON.stringify({ schema: 1, projectId: 'updraft-fake-1', requireSignIn: false, secondFactor: 'off', ios: { apiKey: 'AIzaFakeKeyFakeKeyFakeKeyFakeKeyFakeKey', clientSecret: 'x', guide: { apple: false } } }));
    r = spawnSync(process.execPath, [script, `--config=${cfg}`, `--ios=${dir}`], { encoding: 'utf8' });
    assert.equal(r.status, 1); assert.ok(!r.stderr.includes('"x"'));
    // no config file at all (the default path does not exist in a clean checkout): outputs of an earlier run are removed
    r = spawnSync(process.execPath, [script, `--ios=${dir}`], { encoding: 'utf8', env: { ...process.env, UPDRAFT_ACCOUNTS_CONFIG: '' } });
    if (r.status === 0 && !(await readFile(path.join(IOS_DIR, '../config/accounts.json'), 'utf8').then(() => true, () => false))) {
      assert.equal(await readFile(path.join(dir, 'Config/Accounts.xcconfig'), 'utf8').then(() => true, () => false), false);
      assert.equal(await readdir(path.join(dir, 'Config/Generated')).then(() => true, () => false), false);
    }
    r = spawnSync(process.execPath, [script, '--bogus'], { encoding: 'utf8' });
    assert.equal(r.status, 2);
  } finally { await rm(dir, { recursive: true, force: true }); }
});

test('ios resources: AccountKit carries the common-password list, copied from shared/data', async () => {
  const { planAccountKit } = await import('../../scripts/native/ios-sync-resources.mjs');
  const plan = await planAccountKit();
  assert.deepEqual([...plan.keys()], ['common-passwords.json']);
  assert.ok(plan.get('common-passwords.json').equals(await readFile(path.join(IOS_DIR, 'Packages/AccountKit/Sources/AccountKit/Resources/common-passwords.json'))));
});

// docs/ACCOUNTS-SPEC.md 12.9: an account build declares the email address, the user id and the name as collected; every other build keeps the
// committed manifest. The variant is generated next to the other account outputs and a post-build script of the app target copies it over the bundled one.
const COLLECTED = ['NSPrivacyCollectedDataTypeEmailAddress', 'NSPrivacyCollectedDataTypeUserID', 'NSPrivacyCollectedDataTypeName'];
const APP_PRIVACY = [['Updraft', 'Guide'], ['UpdraftController', 'Controller']];
const variant = (dir) => `Config/Generated/Privacy/${dir}/PrivacyInfo.xcprivacy`;

function checkVariant(xml, committed) {
  const block = xml.match(/<key>NSPrivacyCollectedDataTypes<\/key>\s*<array>([\s\S]*?)<\/array>\s*<key>NSPrivacyAccessedAPITypes/)?.[1] ?? '';
  const entries = [...block.matchAll(/<dict>([\s\S]*?<\/array>\s*)<\/dict>/g)].map((m) => m[1]);
  assert.deepEqual(entries.map((e) => e.match(/<key>NSPrivacyCollectedDataType<\/key>\s*<string>([^<]+)</)?.[1]), COLLECTED);
  for (const e of entries) {
    assert.match(e, /<key>NSPrivacyCollectedDataTypeLinked<\/key>\s*<true\/>/);
    assert.match(e, /<key>NSPrivacyCollectedDataTypeTracking<\/key>\s*<false\/>/);
    assert.match(e, /<key>NSPrivacyCollectedDataTypePurposes<\/key>\s*<array>\s*<string>NSPrivacyCollectedDataTypePurposeAppFunctionality<\/string>\s*<\/array>/);
  }
  // nothing else differs: tracking stays off, the required-reason APIs stay declared
  assert.equal(xml.replace(/(<key>NSPrivacyCollectedDataTypes<\/key>\s*)<array>[\s\S]*?<\/array>(\s*<key>NSPrivacyAccessedAPITypes)/, '$1<array/>$2'), committed);
}

test('ios accounts (12.9): a configured app gets a manifest declaring email, user id and name, an app without accounts gets none', async () => {
  const { buildFiles } = await import('../../scripts/native/ios-accounts.mjs');
  const { validateAccountsConfig } = await import('../../scripts/accounts-config.mjs');
  const inputs = { appEntitlements: await iosFile('Config/App.entitlements'), controllerEntitlements: await iosFile('Config/Controller.entitlements'), privacyManifest: await iosFile('Shared/PrivacyInfo.xcprivacy') };
  const raw = { schema: 1, projectId: 'updraft-fake-1', requireSignIn: false, secondFactor: 'off', ios: { apiKey: 'AIzaFakeKeyFakeKeyFakeKeyFakeKeyFakeKey', guide: { apple: false }, controller: { apple: false } } };
  for (const apps of [['guide', 'controller'], ['guide'], ['controller']]) {
    const c = structuredClone(raw);
    for (const a of ['guide', 'controller']) if (!apps.includes(a)) delete c.ios[a];
    const out = buildFiles(validateAccountsConfig(c).config, inputs);
    for (const [target, dir] of APP_PRIVACY) {
      const rel = variant(dir).replace('Config/Generated/', '');
      assert.ok(!out.xcconfig.includes('PRIVACY'), 'no build setting chooses the manifest');
      if (!apps.includes(dir.toLowerCase())) { assert.equal(out.generated[rel], undefined, `${target}: no variant`); continue; }
      checkVariant(out.generated[rel], inputs.privacyManifest);
    }
  }
  assert.throws(() => buildFiles(validateAccountsConfig(structuredClone(raw)).config, { ...inputs, privacyManifest: '<plist/>' }), /privacy manifest/);
});

test('ios accounts (12.9): the committed manifest is the only manifest source, and only the two apps have the copying script', async () => {
  const p = await fresh(), vars = xcconfigDefaults();
  for (const [target, dir] of APP_PRIVACY) {
    const t = p.targets[target];
    assert.ok(t.sources.some((s) => s.path === 'Shared'), 'the committed manifest is a source');
    assert.equal(t.settings.base.EXCLUDED_SOURCE_FILE_NAMES, undefined);
    assert.equal(t.settings.base.ENABLE_USER_SCRIPT_SANDBOXING, 'NO');
    assert.deepEqual(t.postBuildScripts.map((s) => [s.script.trim(), s.basedOnDependencyAnalysis]), [[accountPrivacyScript(dir), false]]);
  }
  for (const [name, t] of Object.entries(p.targets)) {
    assert.ok(!t.sources.some((s) => s.path.includes('Generated')), name);
    if (!APP_PRIVACY.some(([n]) => n === name)) assert.ok(!JSON.stringify(t).includes('Privacy/'), name);
  }
  assert.ok(!Object.keys(vars).some((k) => k.includes('PRIVACY')));
  assert.deepEqual(await check4(p), []);
  // the validator notices a copy that would not happen
  const q = await fresh();
  delete q.targets.Updraft.postBuildScripts;
  assert.ok((await check4(q)).some((m) => m.startsWith('Updraft: no post-build script')));
  const r = await fresh();
  delete r.targets.UpdraftController.settings.base.ENABLE_USER_SCRIPT_SANDBOXING;
  assert.ok((await check4(r)).some((m) => m.startsWith('UpdraftController: ENABLE_USER_SCRIPT_SANDBOXING')));
  // no source may be missing, optional or not
  const o = await fresh();
  o.targets.Updraft.sources.push({ path: 'Config/Generated/Nope', optional: true });
  assert.equal((await check1(o)).length, 1);
});

test('ios validate check 4: a second PrivacyInfo source is refused, however it gets in', async () => {
  for (const [target, source] of [
    ['Updraft', { path: variant('Guide'), optional: true }],
    ['UpdraftController', { path: variant('Controller'), optional: true }],
    ['Updraft', { path: 'Config' }], // a folder that holds the generated manifests in an account checkout
    ['UpdraftShare', { path: 'Elsewhere/PrivacyInfo.xcprivacy' }],
    ['UpdraftShare', { path: 'Shared' }], // the committed one a second time
  ]) {
    const p = await fresh();
    p.targets[target].sources.push(source);
    const problems = await check4(p);
    assert.ok(problems.some((m) => m.startsWith(`${target}: `) && m.includes('second PrivacyInfo source')), `${source.path}: ${problems.join('\n')}`);
  }
});

test('ios accounts (12.9): the post-build script replaces the bundled manifest only when the generated one exists', async () => {
  const { spawnSync } = await import('node:child_process');
  const p = await fresh();
  const dir = await mkdtemp(path.join(os.tmpdir(), 'updraft privacy '));
  try {
    for (const [target, name] of APP_PRIVACY) {
      const src = path.join(dir, target, 'src'), bundle = path.join(dir, target, 'build', 'X.app');
      await mkdir(bundle, { recursive: true });
      await mkdir(path.dirname(path.join(src, variant(name))), { recursive: true });
      const bundled = path.join(bundle, 'PrivacyInfo.xcprivacy');
      await writeFile(bundled, 'committed');
      const run = () => spawnSync('/bin/sh', ['-c', p.targets[target].postBuildScripts[0].script], { encoding: 'utf8', env: { SRCROOT: src, TARGET_BUILD_DIR: path.join(dir, target, 'build'), UNLOCALIZED_RESOURCES_FOLDER_PATH: 'X.app' } });
      let r = run();
      assert.equal(r.status, 0, r.stderr);
      assert.equal(await readFile(bundled, 'utf8'), 'committed');
      await writeFile(path.join(src, variant(name)), 'account');
      r = run();
      assert.equal(r.status, 0, r.stderr);
      assert.equal(await readFile(bundled, 'utf8'), 'account');
    }
  } finally { await rm(dir, { recursive: true, force: true }); }
});
