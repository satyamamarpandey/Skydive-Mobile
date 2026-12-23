// The iOS skeleton (docs/NATIVE-APPS-SPEC.md phase I0): ios/project.yml, the plists, the privacy manifest and
// .github/workflows/ios.yml are checked without a Mac (scripts/native/ios-validate.mjs, seven checks). Offline and fast.
// The negative cases mutate the parsed project in memory, so each check is shown to fail when it should.

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { validate, loadProject, check1, check2, check3, check4, check5, check6, check7, workflowProblems, referencedPaths, controllerLeakProblems, controllerAppProblems, CONTROLLER_TARGETS } from '../../scripts/native/ios-validate.mjs';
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
