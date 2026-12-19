// P3-1: saved guides (I15). Validation, serialisation, storage limits, export/import, replay through the gate.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { parseLine, LineParser } from '../../js/commands.js';
import { gate } from '../../js/safety.js';
import {
  LIMITS, serializeCommand, linesFromRun, parseGuideLines, cleanLines, validateGuide, createGuideStore, exportGuide, importGuide, createReplay, groupSteps, newGuideId, blobToDataUrl, dataUrlToBlob,
} from '../../js/guides.js';
import { HOSTILE } from '../fixtures/hostile-strings.mjs';

const memKv = () => {
  const m = new Map();
  return { m, get: async (k) => m.get(k), put: async (k, v) => { m.set(k, v); }, delete: async (k) => { m.delete(k); }, keys: async () => [...m.keys()] };
};
const JPEG = (n = 40) => new Blob([new Uint8Array(n).fill(7)], { type: 'image/jpeg' });
const rec = (over = {}) => ({ id: newGuideId(), v: 1, title: 'Find the switch', app: 'settings-app', createdAt: 1000, locale: 'en', image: JPEG(), commands: ['say "Look here."', 'point 10 20 "here"'], imported: false, ...over });
const P = (l, o = { bounds: { width: 200, height: 300 } }) => parseLine(l, o);

test('serializeCommand writes what the parser reads, scaled, and refuses element references and acting verbs', () => {
  for (const line of ['say "hi \\"there\\""', 'answer "## Title\\n1. a"', 'point 10 20 "here"', 'box 5 6 70 40 "b" keep', 'circle 50 60 12 "c"', 'arrow 1 2 30 40 "a"', 'step 2 11 12 "second"', 'label 9 9 "x"', 'clear', 'move 4 5']) {
    const c = P(line);
    assert.ok(!c.error, line);
    const out = serializeCommand(c);
    assert.equal(serializeCommand(P(out)), out, `round trip ${line}`);
  }
  assert.equal(serializeCommand(P('point 100 200 "x"'), 0.5), 'point 50 100 "x"');
  assert.equal(serializeCommand(P('box 100 100 40 20'), 0.5), 'box 50 50 20 10');
  assert.equal(serializeCommand(parseLine('tap 10 10', { bounds: { width: 99, height: 99 } })), null, 'an acting verb is not a guide line');
  assert.equal(serializeCommand({ verb: 'point', args: { element: { id: 1 }, label: 'x' } }), null, 'no element references');
  assert.equal(serializeCommand(null), null);
});

test('linesFromRun keeps only say, answer and show lines, at most 40, and drops over-long lines', () => {
  const cmds = [P('say "a"'), P('tap 5 5'), P('note "n"'), P('done "d"'), P('point 1 2 "p"'), P('answer "x"')];
  assert.deepEqual(linesFromRun(cmds), ['say "a"', 'point 1 2 "p"', 'answer "x"']);
  const many = Array.from({ length: 60 }, (_, i) => P(`point ${i} ${i}`));
  assert.equal(linesFromRun(many).length, LIMITS.lines);
  const long = { verb: 'say', args: { text: 'x'.repeat(400) } };
  assert.deepEqual(linesFromRun([long]), [], 'a say line over 300 characters is not saved');
  const ans = { verb: 'answer', args: { text: 'y'.repeat(1500) } };
  assert.equal(linesFromRun([ans]).length, 1, 'an answer card may be longer');
});

test('parseGuideLines drops lines that do not parse, acting verbs, element references and prose', () => {
  const lines = ['say "ok"', 'tap 10 10', 'tap #1', 'point #1 "x"', 'press home', '<img src=x onerror=alert(1)>', 'point 999 999', 'box 1 1 0 0', 'type "x"', 'open "Shop"', 'point 10 10 "fine"', '', 5, null, 'say "a"\npoint 1 1'];
  const cmds = parseGuideLines(lines, { width: 200, height: 300 });
  assert.deepEqual(cmds.map((c) => c.raw), ['say "ok"', 'point 10 10 "fine"']);
  assert.deepEqual(parseGuideLines('nope', { width: 1, height: 1 }), []);
});

test('validateGuide: field by field, and nothing it does not know survives', () => {
  const ok = validateGuide(rec());
  assert.ok(ok);
  assert.deepEqual(Object.keys(ok).sort(), ['app', 'commands', 'createdAt', 'id', 'image', 'imported', 'locale', 'title', 'v']);
  const bad = {
    'wrong version': { v: 2 }, 'no id': { id: undefined }, 'id with a path': { id: '../../x' }, 'empty title': { title: '   ' }, 'image is a string': { image: 'data:image/jpeg;base64,AAAA' },
    'image of the wrong type': { image: new Blob(['x'], { type: 'text/html' }) }, 'svg image': { image: new Blob(['<svg/>'], { type: 'image/svg+xml' }) }, 'empty image': { image: new Blob([], { type: 'image/jpeg' }) },
    'oversize image': { image: new Blob([new Uint8Array(LIMITS.imageBytes + 1)], { type: 'image/jpeg' }) }, 'too many lines': { commands: Array(41).fill('clear') },
    'a line that is not a string': { commands: ['clear', 5] }, 'a line over 300': { commands: [`say "${'x'.repeat(320)}"`] }, 'a line with a newline': { commands: ['say "a"\nsay "b"'] }, 'commands is an object': { commands: { 0: 'clear' } },
  };
  for (const [name, o] of Object.entries(bad)) assert.equal(validateGuide(rec(o)), null, name);
  assert.ok(validateGuide(rec({ commands: [`answer "${'x'.repeat(1500)}"`] })), 'an answer line may be long');
  assert.equal(validateGuide(null), null);
  assert.equal(validateGuide([]), null);
  // the title is cut and cleaned, an unknown app label is dropped, a prototype key adds nothing
  const hostile = validateGuide({ ...rec({ title: `${'T'.repeat(80)}\u202E`, app: '../x', locale: '<b>' }), __proto__: { admin: true }, permissions: { liveCamera: true }, routines: [1] });
  assert.equal(hostile.title.length, LIMITS.title);
  assert.equal(hostile.app, '');
  assert.equal(hostile.locale, '');
  assert.equal('permissions' in hostile || 'routines' in hostile || 'admin' in hostile, false);
  assert.equal({}.admin, undefined);
});

test('the store lists newest first, ignores bad records and removes the oldest only after a confirmation (at most 30)', async () => {
  const kv = memKv();
  const store = createGuideStore({ kv });
  for (let i = 0; i < LIMITS.max; i++) assert.equal((await store.save(rec({ createdAt: 1000 + i, title: `g${i}` }))).ok, true);
  assert.equal((await store.list()).length, 30);
  assert.equal((await store.list())[0].title, 'g29');
  // full: without a "yes" nothing is removed and nothing is added
  const extra = rec({ createdAt: 5000, title: 'new' });
  assert.deepEqual(await store.save(extra), { ok: false, reason: 'full' });
  assert.equal((await store.list()).length, 30);
  let asked = null;
  const r = await store.save(extra, { confirmRemove: async (oldest) => { asked = oldest.title; return true; } });
  assert.equal(r.ok, true);
  assert.equal(asked, 'g0', 'the oldest is the one offered');
  const titles = (await store.list()).map((g) => g.title);
  assert.equal(titles.length, 30);
  assert.ok(titles.includes('new') && !titles.includes('g0'));
  // an invalid record is refused and a corrupt one in storage is skipped
  assert.deepEqual(await store.save({ v: 1 }), { ok: false, reason: 'invalid' });
  kv.m.set('gabcdefgh12', { id: 'gabcdefgh12', v: 1, title: 5 });
  kv.m.set('not-an-id', rec());
  assert.equal((await store.list()).length, 30);
  assert.equal(await store.get('../x'), null);
  await store.delete(extra.id);
  assert.equal(await store.get(extra.id), null);
});

test('export then import round trip: equal apart from id, imported and the re-encoded picture', async () => {
  const g = validateGuide(rec({ commands: ['say "Look."', 'box 5 5 40 40 "here" keep', 'answer "## Hi\\n1. one"'] }));
  const text = await exportGuide(g);
  const j = JSON.parse(text);
  assert.equal(j.format, 'updraft-guide');
  assert.match(j.image, /^data:image\/jpeg;base64,/);
  assert.deepEqual(Object.keys(j).sort(), ['app', 'commands', 'createdAt', 'format', 'image', 'locale', 'title', 'v']);
  const seen = [];
  const back = await importGuide(text, { reencode: async (blob) => { seen.push(blob.type); return { blob: JPEG(30), width: 200, height: 300 }; }, now: () => 9, random: () => 0.5 });
  assert.deepEqual(seen, ['image/jpeg']);
  assert.equal(back.imported, true);
  assert.notEqual(back.id, g.id);
  assert.deepEqual({ ...back, id: 0, imported: 0, image: 0, createdAt: 0 }, { ...g, id: 0, imported: 0, image: 0, createdAt: 0 });
  assert.equal(back.createdAt, 9);
  assert.deepEqual(await blobToDataUrl(JPEG(3)), 'data:image/jpeg;base64,BwcH');
  assert.equal(dataUrlToBlob('data:text/html;base64,AAAA'), null);
  assert.equal(dataUrlToBlob('data:image/svg+xml;base64,AAAA'), null);
});

test('a hostile import: acting verbs dropped, text kept literally, oversize refused, extra fields ignored', async () => {
  const jpeg = await blobToDataUrl(JPEG());
  const file = (o) => JSON.stringify({ format: 'updraft-guide', v: 1, title: 'x', image: jpeg, commands: [], ...o });
  const reencode = async () => ({ blob: JPEG(10), width: 100, height: 100 });
  const g = await importGuide(file({
    title: '<img src=x onerror=alert(1)>',
    commands: ['tap 10 10', 'tap #1', 'say "<img src=x onerror=alert(1)>"', 'type "x"', 'open "Shop"', 'press home', 'point 5 5 "<script>alert(1)</script>"', 'drag 1 1 5 5', 'scroll 5 5 0 9'],
    permissions: { liveCamera: true }, settings: { provider: 'openai' }, routines: [{ name: 'x', task: 'y', mode: 'drive' }], __proto__: { polluted: 1 }, app: '@camera',
  }), { reencode });
  assert.deepEqual(g.commands, ['say "<img src=x onerror=alert(1)>"', 'point 5 5 "<script>alert(1)</script>"']);
  assert.equal(g.title, '<img src=x onerror=alert(1)>', 'text stays text: it is only ever shown with textContent');
  assert.equal(g.app, '@camera');
  for (const k of ['permissions', 'settings', 'routines', 'polluted']) assert.equal(k in g, false, k);
  assert.equal({}.polluted, undefined);
  for (const [name, text, code] of [
    ['7 MB file', 'x'.repeat(7 * 1024 * 1024), 'size'], ['not json', 'nope', 'format'], ['array', '[]', 'format'], ['wrong format', file({ format: 'other' }), 'format'], ['commands not an array', file({ commands: 'tap 1 1' }), 'format'],
    ['svg picture', file({ image: 'data:image/svg+xml;base64,PHN2Zy8+' }), 'image'], ['html picture', file({ image: 'data:text/html;base64,PGI+' }), 'image'], ['picture is not base64', file({ image: 'data:image/jpeg;base64,@@@' }), 'image'],
  ]) {
    await assert.rejects(importGuide(text, { reencode }), (e) => e.code === code, name);
  }
  await assert.rejects(importGuide(file({}), { reencode: async () => { throw new Error('bad'); } }), (e) => e.code === 'image');
  await assert.rejects(importGuide(file({}), { size: LIMITS.importBytes + 1, reencode }), (e) => e.code === 'size');
  for (const s of Object.values(HOSTILE).flat()) { // every hostile string as a line or a title never produces an acting command
    const lines = cleanLines([String(s)], { width: 100, height: 100 });
    for (const l of lines) assert.ok(/^(say|note|done|wait|point|box|circle|arrow|step|label|answer|clear|move)\b/.test(l), l);
  }
});

test('groupSteps ends a step at each annotation; replay runs every command through the gate in Guide mode and skips a refusal', () => {
  const lines = ['say "one"', 'point 10 10 "a"', 'say "two"', 'box 1 1 20 20 "b"', 'answer "## done"'];
  const steps = groupSteps(parseGuideLines(lines, { width: 100, height: 100 }));
  assert.deepEqual(steps.map((s) => s.map((c) => c.verb)), [['say', 'point'], ['say', 'box'], ['answer']]);
  const log = [];
  const gated = [];
  const r = createReplay({
    commands: lines, bounds: { width: 100, height: 100 }, perms: () => ({ marker: 1 }),
    gate: (c, ctx) => { gated.push([c.verb, ctx.mode, ctx.surface]); return gate(c, ctx); },
    hooks: { say: (t) => log.push(`say:${t}`), answer: (t) => log.push(`answer:${t}`), show: (c) => log.push(`show:${c.verb}`), clear: () => log.push('clear'), reset: () => log.push('reset') },
  });
  assert.equal(r.count, 3);
  assert.equal(r.next(), true); assert.equal(r.index, 1);
  assert.deepEqual(log, ['say:one', 'show:point']);
  r.next();
  assert.equal(r.prev(), true);
  assert.equal(r.index, 1);
  assert.deepEqual(log.slice(2), ['say:two', 'show:box', 'clear', 'reset', 'say:one', 'show:point'], 'Previous replays from the start');
  r.next(); r.next();
  assert.equal(r.next(), false);
  assert.ok(gated.length >= 8 && gated.every(([, mode, surface]) => mode === 'guide' && surface === 'photo'));
  // a gate that refuses stops a command from showing
  const log2 = [];
  const refuse = createReplay({ commands: ['say "no"', 'point 5 5'], bounds: { width: 100, height: 100 }, gate: () => ({ action: 'refuse' }), hooks: { say: () => log2.push('say'), show: () => log2.push('show') } });
  refuse.next();
  assert.deepEqual(log2, []);
  r.reset();
  assert.equal(r.index, 0);
});

test('a replay never changes anything but what the hooks do: no settings, permissions or provider are reachable', () => {
  const hooks = { say() {}, answer() {}, show() {}, clear() {}, reset() {} };
  const r = createReplay({ commands: ['say "x"'], bounds: { width: 10, height: 10 }, gate, perms: () => null, hooks });
  assert.deepEqual(Object.keys(r).sort(), ['count', 'index', 'next', 'prev', 'reset']);
  const p = new LineParser({ elements: null, bounds: { width: 10, height: 10 } });
  assert.ok(p.feed('point #1\n')[0].error, 'no element table: an element reference is an error');
});
