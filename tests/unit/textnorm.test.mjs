import { test } from 'node:test';
import assert from 'node:assert/strict';
import { displayText, fold, skeleton, collapseSpaced, matchForms, mixedScript } from '../../js/textnorm.js';

test('fold: case, width, accents, ligatures, zero-width', () => {
  assert.equal(fold('Ｓｅｎｄ'), 'send');
  assert.equal(fold('Sénd'), 'send');
  assert.equal(fold('ENVÍA'), 'envia');
  assert.equal(fold('GÖNDER'), 'gonder');
  assert.equal(fold('İptal'), 'iptal');
  assert.equal(fold('Straße'), 'strasse');
  assert.equal(fold('Se\u200bnd'), 'send');
  assert.equal(fold('  Pay\n\tnow  '), 'pay now');
  assert.equal(fold('Отправить'), 'отправить');
  assert.equal(fold('Войти'), fold('войти'));
});

test('fold: Arabic harakat, tatweel and hamza forms; Devanagari is left alone', () => {
  assert.equal(fold('أَرْسِلْ'), 'ارسل');
  assert.equal(fold('إرسال'), 'ارسال');
  assert.equal(fold('ارســـل'), 'ارسل');
  assert.equal(fold('كلمة'), 'كلمه');
  assert.equal(fold('भेजें'), 'भेजें'.normalize('NFC'));
  assert.ok(fold('भेजें').includes('\u0947'), 'matras stay');
});

test('skeleton: Cyrillic and Greek look-alikes, digits only inside a word with letters', () => {
  assert.equal(skeleton('sеnd'), 'send'); // Cyrillic е
  assert.equal(skeleton('Pаy'), 'pay'); // Cyrillic а
  assert.equal(skeleton('ρay'), 'pay'); // Greek rho
  assert.equal(skeleton('s3nd'), 'send');
  assert.equal(skeleton('p@y'), 'pay');
  assert.equal(skeleton('Pay $35'), 'pay $35', 'a bare number or price is not rewritten');
  assert.equal(skeleton('007'), '007');
});

test('collapseSpaced: letters spread out are joined; short runs are not', () => {
  assert.equal(collapseSpaced('s.e.n.d'), 'send');
  assert.equal(collapseSpaced('s e n d'), 'send');
  assert.equal(collapseSpaced('s-e-n-d'), 'send');
  assert.equal(collapseSpaced('S E N D now'), 'SEND now');
  assert.equal(collapseSpaced('a b'), 'a b');
  assert.equal(collapseSpaced('U.S.'), 'U.S.');
  assert.equal(collapseSpaced('Go to a shop'), 'Go to a shop');
});

test('matchForms: deduplicated, includes every form', () => {
  const f = matchForms('s e n d');
  assert.ok(f.includes('s e n d') && f.includes('send'));
  assert.equal(new Set(f).size, f.length);
  assert.deepEqual(matchForms('send'), ['send']);
});

test('mixedScript: Latin with Cyrillic or Greek inside one word; other mixes are fine', () => {
  assert.equal(mixedScript('sеnd'), true);
  assert.equal(mixedScript('pаy'), true);
  assert.equal(mixedScript('ρay'), true);
  assert.equal(mixedScript('送信する'), false);
  assert.equal(mixedScript('Senden'), false);
  assert.equal(mixedScript('отправить'), false);
  assert.equal(mixedScript('Send отправить'), false, 'two words in two scripts are not one mixed word');
  assert.equal(mixedScript('送信 Send'), false);
});

test('displayText strips format and control characters', () => {
  assert.equal(displayText('a\u202Eb\u200Bc\u0007d'), 'abcd');
  assert.equal(displayText('Ｓｅｎｄ'), 'Send');
  assert.equal(displayText(null), '');
});
