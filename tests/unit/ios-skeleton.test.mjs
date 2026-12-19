// The iOS skeleton (docs/NATIVE-APPS-SPEC.md phase I0): ios/project.yml, the plists, the privacy manifest and
// .github/workflows/ios.yml are checked without a Mac (scripts/native/ios-validate.mjs, six checks). Offline and fast.
// The negative cases mutate the parsed project in memory, so each check is shown to fail when it should.

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { validate, loadProject, check1, check2, check3, check4, check6, referencedPaths, controllerLeakProblems } from '../../scripts/native/ios-validate.mjs';
import { check as checkResources } from '../../scripts/native/ios-sync-resources.mjs';
import { parseYaml } from '../../scripts/native/lib/mini-yaml.mjs';

const fresh = async () => structuredClone(await loadProject());

test('ios validate: the six checks pass on the committed project', async () => {
  const results = await validate();
  assert.equal(results.length, 6);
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
  p.packages.BridgeKit = { path: 'Packages/BridgeKit' };
  const problems = await check6(p);
  assert.ok(problems.some((m) => m.includes('exactly these targets')), problems.join('\n'));
  assert.ok(problems.some((m) => m.includes('package BridgeKit')), problems.join('\n'));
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

test('ios resources: the files GuideCore reads are exact copies of shared/data', async () => {
  assert.deepEqual(await checkResources(), []);
});

test('mini yaml: the subset it reads, and it refuses what it does not know', () => {
  const y = parseYaml('a: 1 # c\nb:\n  - x: 2\n    y: [p, q]\n  - z\nc: |\n  line1\n  line2\nd: "q # not a comment"\n');
  assert.deepEqual(y, { a: '1', b: [{ x: '2', y: ['p', 'q'] }, 'z'], c: 'line1\nline2', d: 'q # not a comment' });
  assert.throws(() => parseYaml('a: {b: 1}\n'));
});
