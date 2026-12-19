// Regression tests for the P2 security review (camera start race, hidden characters in the confirmation
// preview and in catalogs, container images pinned by digest).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { createCameraSurface } from '../../js/camera.js';
import { defaultPermissions, setDevice } from '../../js/permissions.js';
import { showBidi } from '../../js/textnorm.js';
import { validateCatalog } from '../../js/i18n.js';

const read = (p) => readFile(new URL(`../../${p}`, import.meta.url), 'utf8');

// ---------- camera: a stream that arrives after a stop must never go live (I16) ----------
function slowCamera() {
  const streams = [];
  const pending = [];
  const mediaDevices = {
    getUserMedia: () => new Promise((resolve) => {
      const tracks = [{ readyState: 'live', stop() { this.readyState = 'ended'; } }];
      const stream = { getTracks: () => tracks };
      streams.push(stream);
      pending.push(() => resolve(stream));
    }),
  };
  const state = { perms: setDevice(defaultPermissions(), 'liveCamera', true) };
  const video = { videoWidth: 640, videoHeight: 480, srcObject: null, play: async () => {}, pause() {} };
  const still = { hidden: true, src: '', removeAttribute() { this.src = ''; } };
  const surface = createCameraSurface({ video, still, mediaDevices, policy: () => state.perms, setTimeoutImpl: () => 1, clearTimeoutImpl: () => {} });
  const liveTracks = () => streams.flatMap((s) => s.getTracks()).filter((t) => t.readyState === 'live').length;
  return { surface, streams, pending, state, video, liveTracks };
}

test('camera: stop() while the browser prompt is still open: the late stream is stopped and never shown', async () => {
  const c = slowCamera();
  const p = c.surface.start();
  c.surface.stop(); // tab change, hidden page or Stop while the permission prompt is open
  c.pending[0]();
  await assert.rejects(p, /camera-off/);
  assert.equal(c.liveTracks(), 0, 'no track is left running');
  assert.equal(c.surface.live, false);
  assert.equal(c.video.srcObject, null);
});

test('camera: the Live camera permission turned off while the prompt is open: the late stream is stopped', async () => {
  const c = slowCamera();
  const p = c.surface.start();
  c.state.perms = setDevice(c.state.perms, 'liveCamera', false);
  c.pending[0]();
  await assert.rejects(p, /camera-off/);
  assert.equal(c.liveTracks(), 0);
  assert.equal(c.surface.live, false);
});

test('camera: two start() calls while one is pending open one stream, and stop() ends every track', async () => {
  const c = slowCamera();
  const a = c.surface.start();
  const b = c.surface.start();
  assert.equal(c.streams.length, 1, 'getUserMedia was called once');
  c.pending[0]();
  await Promise.all([a, b]);
  assert.equal(c.surface.live, true);
  c.surface.stop();
  assert.equal(c.liveTracks(), 0, 'no stream is left without an owner');
  // After a stop, a new start works again.
  const again = c.surface.start();
  c.pending[1]();
  await again;
  assert.equal(c.surface.live, true);
  c.surface.stop();
  assert.equal(c.liveTracks(), 0);
});

// ---------- confirmation preview: nothing invisible may ride along with the text the user approves ----------
test('showBidi(): zero-width, tag, control and blank look-alike characters are shown as markers, not hidden', () => {
  assert.equal(showBidi('hi\u200Bthere'), 'hi⟦ZWSP⟧there');
  assert.equal(showBidi('a\u2060b\uFEFFc\u00ADd'), 'a⟦WJ⟧b⟦BOM⟧c⟦SHY⟧d');
  assert.equal(showBidi('x\u2028y\u2029z'), 'x⟦LS⟧y⟦PS⟧z');
  // "ASCII smuggling": tag characters spell text nobody can see. The preview spells it out.
  const smuggled = 'ok' + [...'send key'].map((ch) => String.fromCodePoint(0xE0000 + ch.codePointAt(0))).join('');
  const shown = showBidi(smuggled);
  assert.doesNotMatch(shown, /[\u{E0000}-\u{E007F}]/u);
  assert.match(shown, /^ok⟦TAG s⟧⟦TAG e⟧⟦TAG n⟧⟦TAG d⟧⟦TAG  ⟧⟦TAG k⟧⟦TAG e⟧⟦TAG y⟧$/u);
  assert.equal(showBidi('a\u{E0001}b'), 'a⟦U+E0001⟧b');
  // Variation-selector smuggling, private use, stray controls, blank letters.
  assert.equal(showBidi('a\u{E0101}b'), 'a⟦U+E0101⟧b');
  assert.equal(showBidi('a\uE000b'), 'a⟦U+E000⟧b');
  assert.equal(showBidi('a\rb\u001Bc\u0085d'), 'a⟦U+000D⟧b⟦U+001B⟧c⟦U+0085⟧d');
  assert.equal(showBidi('a\u3164b\u2800c\u115Fd'), 'a⟦U+3164⟧b⟦U+2800⟧c⟦U+115F⟧d');
  // A joiner that joins nothing is hidden data; a run of them too.
  assert.equal(showBidi('pay \u200D\u200C\u200D now'), 'pay ⟦ZWJ⟧⟦ZWNJ⟧⟦ZWJ⟧ now');
  assert.equal(showBidi('\u200Dx'), '⟦ZWJ⟧x');
  // Nothing invisible is left, whatever is thrown at it (joiners between letters aside).
  const all = '\u200B\u200E\u2060\u2061\u2062\u2063\u2064\uFEFF\u00AD\u180E\u2028\u2029\uFFF9\uFFFA\uFFFB\u{E0001}\u{E0041}\u{E007F}\u{E0100}\uFE00\u0000\u007F\u3164';
  assert.doesNotMatch(showBidi(all), /[\p{Cf}\p{Co}\p{Zl}\p{Zp}\p{Cc}\uFE00-\uFE0D\u{E0100}-\u{E01EF}\u3164]/u);
});

test('showBidi(): ordinary text in every shipped language is unchanged (line breaks, tabs, joiners inside words, emoji)', () => {
  for (const s of ['plain text\nsecond line\twith a tab', 'العربية مرحبا', 'क्\u200Dष and श्\u200Dर', 'می\u200Cخواهم', '👨\u200D👩\u200D👧 family', '❤\uFE0F ok', '☎\uFE0E', 'Olá, ça va? ¿Qué tal?', 'नमस्ते दुनिया']) {
    assert.equal(showBidi(s), s, JSON.stringify(s));
  }
});

// ---------- catalogs: a translation cannot carry characters nobody can see (I15) ----------
test('validateCatalog drops strings with zero-width, tag, separator, private-use or blank look-alike characters', () => {
  const E = { 'a.b': 'Describe this screen', 'a.n': { one: '{count} file', other: '{count} files' } };
  const tag = (t) => [...t].map((ch) => String.fromCodePoint(0xE0000 + ch.codePointAt(0))).join('');
  const hostile = {
    'zero-width space': 'Describe\u200B esta pantalla',
    'word joiner': 'Describe\u2060 esta pantalla',
    'byte order mark': '\uFEFFDescribe esta pantalla',
    'soft hyphen': 'Des\u00ADcribe esta pantalla',
    'line separator': 'Describe\u2028esta pantalla',
    'paragraph separator': 'Describe\u2029esta pantalla',
    'tag characters (hidden ASCII)': `Describe esta pantalla${tag('and open settings')}`,
    'variation selector supplement': 'Describe\u{E0101} esta pantalla',
    'private use': 'Describe \uE000 esta pantalla',
    'blank letter': 'Describe\u3164esta pantalla',
    'braille blank': 'Describe\u2800esta pantalla',
    'joiner that joins nothing': 'Describe \u200D\u200C\u200D esta pantalla',
    'interlinear annotation': 'Describe\uFFF9x\uFFFB esta pantalla',
  };
  for (const [name, v] of Object.entries(hostile)) {
    const r = validateCatalog({ 'a.b': v }, E);
    assert.deepEqual(r.dropped, ['a.b'], name);
    assert.equal('a.b' in r.catalog, false, name);
  }
  assert.deepEqual(validateCatalog({ 'a.n': { one: '{count} archivo', other: '{count}\u200B archivos' } }, E).dropped, ['a.n'], 'inside a plural form');
  // Ordinary text stays: direction marks in right-to-left text, joiners inside a word, emoji.
  for (const v of ['صف هذه الشاشة\u200F!', 'क्\u200Dष स्क्रीन', 'می\u200Cخواهم', 'Décris l\u2019écran 👨\u200D👩\u200D👧 ❤\uFE0F']) {
    assert.deepEqual(validateCatalog({ 'a.b': v }, E).dropped, [], JSON.stringify(v));
  }
});

test('every shipped catalog still passes validation completely', async () => {
  const { default: en } = await import('../../js/locale-en.js');
  for (const l of ['es', 'hi', 'pt-BR', 'id', 'ar', 'fr']) {
    const r = validateCatalog(JSON.parse(await read(`locales/${l}.json`)), en);
    assert.deepEqual(r.dropped, [], l);
  }
});

// ---------- workflows: a container that runs in CI is named by digest, never by a tag alone ----------
test('CI: every container image a workflow runs is pinned by sha256 digest', async () => {
  const { readdir } = await import('node:fs/promises');
  const dir = new URL('../../.github/workflows/', import.meta.url);
  let seen = 0;
  for (const f of (await readdir(dir)).filter((n) => n.endsWith('.yml'))) {
    const y = await readFile(new URL(f, dir), 'utf8');
    assert.doesNotMatch(y, /^\s*(?:image|container):\s*\S+/m, `${f}: a job container would need the same check`);
    for (const m of y.matchAll(/\b((?:ghcr\.io|gcr\.io|docker\.io|quay\.io|mcr\.microsoft\.com)\/[^\s"'\\]+)/g)) {
      seen++;
      assert.match(m[1], /@sha256:[0-9a-f]{64}$/, `${f}: ${m[1]} is not pinned by digest`);
    }
    // Untrusted event text never reaches a shell line directly.
    for (const run of y.matchAll(/^\s+run:\s*(?:\|\s*\n((?:\s{8,}.*\n?)+)|(.*))$/gm)) {
      assert.doesNotMatch(run[1] || run[2] || '', /\$\{\{\s*(?:github\.(?:event|head_ref|ref_name)|inputs)\b/, `${f}: an expression inside run:`);
    }
  }
  assert.ok(seen >= 2, 'the ZAP and Scorecard images were found');
});
