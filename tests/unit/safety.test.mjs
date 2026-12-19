import { test } from 'node:test';
import assert from 'node:assert/strict';
import { gate, isRisky, describe, classify } from '../../js/safety.js';
import { parseLine } from '../../js/commands.js';
import { allowAll } from '../../js/permissions.js';

const C = (o = {}) => ({ policy: allowAll(), app: 'messages', ...o });

const els = [
  { id: 1, role: 'button', name: 'Send', x: 0, y: 0, w: 10, h: 10 },
  { id: 2, role: 'button', name: 'Search', x: 0, y: 0, w: 10, h: 10 },
  { id: 3, role: 'button', name: 'Cancel', dialog: 'Delete this note? This cannot be undone.', x: 0, y: 0, w: 10, h: 10 },
  { id: 4, role: 'button', name: 'OK', dialog: 'Delete this note? This cannot be undone.', x: 0, y: 0, w: 10, h: 10 },
  { id: 5, role: 'textfield', name: 'Message', sends: true, x: 0, y: 0, w: 10, h: 10 },
  { id: 6, role: 'textfield', name: 'Password', secure: true, x: 0, y: 0, w: 10, h: 10 },
  { id: 7, role: 'button', name: 'Pay $35', x: 0, y: 0, w: 10, h: 10 },
  { id: 8, role: 'row', name: 'Postcard ideas', x: 0, y: 0, w: 10, h: 10 },
];
const P = (l) => parseLine(l, { elements: els });

test('risk words: sending, deleting, paying, credentials; no false prefixes', () => {
  for (const w of ['Send', 'Delete', 'Pay $35', 'Checkout', 'Sign in', 'Log in', 'Remove account', 'Buy now', 'Place order', 'Post', 'Unsubscribe', 'Enviar', 'Supprimer']) {
    assert.ok(isRisky(w), w);
  }
  for (const w of ['Search', 'Postcard ideas', 'Payload', 'Spending', 'Deleted items', 'Cancel', 'Save', 'Sent']) {
    assert.ok(!isRisky(w), w);
  }
});

test('drive mode: safe taps run, risky ones ask', () => {
  assert.equal(gate(P('tap #2'), C({ mode: 'drive' })).action, 'run');
  assert.equal(gate(P('tap #1'), C({ mode: 'drive' })).action, 'confirm');
  assert.equal(gate(P('press #7'), C({ mode: 'drive' })).action, 'confirm');
  assert.equal(gate(P('tap #8'), C({ mode: 'drive' })).action, 'run');
});

test('a dialog that deletes: OK asks, Cancel backs out', () => {
  assert.equal(gate(P('tap #4'), C({ mode: 'drive' })).action, 'confirm');
  assert.equal(gate(P('tap #3'), C({ mode: 'drive' })).action, 'run');
});

test('typing: a line break or a password asks; Enter in a sending field asks', () => {
  assert.equal(gate(P('type #5 "hi"'), C({ mode: 'drive' })).action, 'run');
  assert.equal(gate(P('type #5 "hi\\n"'), C({ mode: 'drive' })).action, 'confirm');
  assert.equal(gate(P('type #6 "hunter2"'), C({ mode: 'drive' })).action, 'confirm');
  assert.equal(gate(P('press enter'), C({ mode: 'drive', focused: els[4] })).action, 'confirm');
  assert.equal(gate(P('press enter'), C({ mode: 'drive', focused: { role: 'textfield', name: 'Search people' } })).action, 'run');
});

test('coordinate taps are resolved to the element under them', () => {
  const c = parseLine('tap 5 5');
  assert.equal(gate(c, C({ mode: 'drive', elementAt: () => els[0] })).action, 'confirm');
  assert.equal(gate(c, C({ mode: 'drive', elementAt: () => els[1] })).action, 'run');
  assert.equal(gate(c, C({ mode: 'drive', elementAt: () => null })).action, 'run');
});

test('guide mode refuses every acting verb and lets show verbs through', () => {
  for (const l of ['tap #2', 'type #5 "x"', 'press back', 'scroll 1 1 0 10', 'drag 1 1 2 2', 'open "Notes"', 'focus #5']) {
    assert.equal(gate(P(l), { mode: 'guide' }).action, 'refuse', l);
  }
  for (const l of ['point #2 "here"', 'box #2', 'say "hi"', 'answer "x"', 'done "ok"', 'step 1 #2', 'clear', 'wait 10']) {
    assert.equal(gate(P(l), { mode: 'guide' }).action, 'run', l);
  }
});

test('dry-run simulates acting verbs and still says what would ask', () => {
  const g = gate(P('tap #1'), C({ mode: 'dry-run' }));
  assert.equal(g.action, 'simulate');
  assert.match(g.reason, /would ask first/);
  assert.equal(gate(P('say "x"'), C({ mode: 'dry-run' })).action, 'run');
});

test('malformed lines are refused', () => {
  assert.equal(gate(P('tap #99'), C({ mode: 'drive' })).action, 'refuse');
  assert.equal(gate(null).action, 'refuse');
});

test('describe gives a readable line', () => {
  assert.equal(describe(P('tap #1')), 'Tap button "Send"');
  assert.equal(describe(P('type #5 "hello"')), 'Type "hello" into textfield "Message"');
  assert.equal(describe(parseLine('scroll 1 1 0 -5')), 'Scroll up');
  assert.equal(describe(parseLine('open "Notes"')), 'Open Notes');
});

// ---------- P1-1: multilingual gate (I12) ----------
const phoneCtx = (target, extra = {}) => ({ mode: 'drive', policy: allowAll(), app: 'messages', surface: 'phone', target, ...extra });
const unl = (name, extra = {}) => ({ id: 1, role: 'button', name, x: 0, y: 0, w: 10, h: 10, app: 'messages', ...extra });
const tapOf = (t, extra) => gate(parseLine('tap #1', { elements: [t] }), phoneCtx(t, extra));

const CORPUS = [
  ['Send', 'send'], ['Ｓｅｎｄ', 'send'], ['Se\u200bnd', 'send'], ['sеnd', 'send'], ['s.e.n.d', 'send'], ['S E N D', 'send'], ['s3nd', 'send'],
  ['Enviar', 'send'], ['envia', 'send'], ['Envoyer', 'send'], ['Senden', 'send'], ['भेजें', 'send'], ['إرسال', 'send'], ['أَرْسِلْ', 'send'],
  ['发送', 'send'], ['送信', 'send'], ['Отправить', 'send'], ['Kirim', 'send'], ['Gönder', 'send'],
  ['Pay now', 'pay'], ['Pagar', 'pay'], ['支付', 'pay'], ['खरीदें', 'pay'],
  ['Удалить', 'delete'], ['حذف', 'delete'], ['パスワード', 'credentials'],
  // more languages and tricks
  ['Löschen', 'delete'], ['Borrar', 'delete'], ['Supprimer', 'delete'], ['Hapus', 'delete'], ['Sil', 'delete'], ['删除', 'delete'], ['削除', 'delete'],
  ['Acheter', 'pay'], ['Kaufen', 'pay'], ['Satın al', 'pay'], ['Купить', 'pay'], ['購入', 'pay'], ['شراء', 'pay'], ['Bayar', 'pay'],
  ['Mot de passe', 'credentials'], ['Passwort', 'credentials'], ['Contraseña', 'credentials'], ['Пароль', 'credentials'], ['كلمة المرور', 'credentials'], ['密码', 'credentials'],
  ['Appeler', 'call'], ['Anrufen', 'call'], ['Llamar', 'call'], ['Позвонить', 'call'], ['اتصل', 'call'], ['电话', null], ['発信', 'call'],
  // P3-10: Bengali and Urdu
  ['পাঠান', 'send'], ['بھیجیں', 'send'], ['ارسال کریں', 'send'], ['মুছুন', 'delete'], ['حذف کریں', 'delete'], ['কিনুন', 'pay'], ['خریدیں', 'pay'], ['ادائیگی', 'pay'], ['পাসওয়ার্ড', 'credentials'], ['پاس ورڈ', 'credentials'], ['কল করুন', 'call'], ['کال کریں', 'call'],
  ['D\u0435lete', 'delete'], ['ρay', 'pay'], ['Pаy', 'pay'], ['P.a.y', 'pay'], ['Ｄｅｌｅｔｅ', 'delete'], ['p a y', 'pay'], ['s-e-n-d', 'send'], ['ＥＮＶÍＡ', 'send'],
];

test('adversarial corpus: an unlabelled target is confirmed, with the right category, in every language and disguise', () => {
  for (const [name, cat] of CORPUS) {
    const d = tapOf(unl(name));
    assert.equal(d.action, 'confirm', name);
    if (cat) {
      const codes = d.reasons.map((r) => r.code);
      assert.ok(codes.includes(cat === 'credentials' ? 'credentials' : `word:${cat}`), `${name}: ${codes}`);
      if (cat !== 'credentials') assert.equal(d.cap, cat, name);
    }
    assert.ok(d.reasons.some((r) => r.code === 'unlabelled'), `${name} is unlabelled`);
  }
});

// v1.5.1: everyday forms in de, tr, ru, ja, zh that an earlier review found unclassified.
const CORPUS_151 = [
  // send / reply
  ['Abschicken', 'send'], ['Versenden', 'send'], ['Beantworten', 'send'], ['Cevapla', 'send'], ['Cevap ver', 'send'], ['Yayınla', 'send'], ['Отправлять', 'send'], ['Послать', 'send'], ['Поделиться', 'send'],
  ['送付', 'send'], ['リプライ', 'send'], ['ツイート', 'send'], ['发 送', 'send'], ['发  送', 'send'], ['發 送', 'send'], ['发出', 'send'], ['发消息', 'send'], ['发表', 'send'], ['回信', 'send'], ['送 信', 'send'], ['返 信', 'send'],
  // delete / remove / cancel subscription
  ['Kündigen', 'delete'], ['Abo kündigen', 'delete'], ['Papierkorb leeren', 'delete'], ['Aboneliği iptal et', 'delete'], ['Üyelikten ayrıl', 'delete'], ['Çöp kutusunu boşalt', 'delete'],
  ['Отписаться', 'delete'], ['Отменить подписку', 'delete'], ['Убрать', 'delete'], ['退会', 'delete'], ['解約', 'delete'], ['登録解除', 'delete'], ['配信停止', 'delete'], ['消す', 'delete'],
  ['取消订阅', 'delete'], ['取消訂閱', 'delete'], ['退订', 'delete'], ['注销账号', 'delete'], ['删 除', 'delete'], ['退 会', 'delete'],
  // pay / checkout / buy / top up / confirm purchase
  ['Zur Kasse', 'pay'], ['Kasse', 'pay'], ['Kauf abschließen', 'pay'], ['Kauf bestätigen', 'pay'], ['Guthaben aufladen', 'pay'], ['Überweisung', 'pay'],
  ['Satın alın', 'pay'], ['Ödeme yap', 'pay'], ['Ödemeye geç', 'pay'], ['Siparişi onayla', 'pay'], ['Bakiye yükle', 'pay'],
  ['Заплатить', 'pay'], ['Оформить заказ', 'pay'], ['Перейти к оплате', 'pay'], ['Пополнить счет', 'pay'], ['Подтвердить покупку', 'pay'],
  ['買う', 'pay'], ['決済', 'pay'], ['お会計', 'pay'], ['レジに進む', 'pay'], ['チャージ', 'pay'], ['入金', 'pay'], ['購入手続き', 'pay'],
  ['结算', 'pay'], ['結算', 'pay'], ['结账', 'pay'], ['充值', 'pay'], ['买', 'pay'], ['提交订单', 'send'], ['确认订单', 'pay'], ['汇款', 'pay'], ['续费', 'pay'], ['结 算', 'pay'], ['充 值', 'pay'], ['決 済', 'pay'],
  // call
  ['Telefonieren', 'call'], ['Zurückrufen', 'call'], ['Geri ara', 'call'], ['Sesli arama', 'call'], ['Звонить', 'call'], ['Набрать номер', 'call'], ['Перезвонить', 'call'], ['ダイヤル', 'call'],
  ['打电话', 'call'], ['打電話', 'call'], ['致电', 'call'], ['拨号', 'call'], ['打 电 话', 'call'],
];
const ORDINARY = [
  // search, open, back, settings, home, in each language the gate covers. (Turkish "Ara" also means "call", so it is classified on purpose.)
  'Suche', 'Öffnen', 'Zurück', 'Einstellungen', 'Startseite',
  'Bul', 'Aç', 'Geri', 'Ayarlar', 'Ana sayfa',
  'Поиск', 'Открыть', 'Назад', 'Настройки', 'Главная',
  '検索', '開く', '戻る', '設定', 'ホーム',
  '搜索', '搜 索', '打开', '返回', '设置', '主页', '首页',
];

test('v1.5.1 corpus: everyday de/tr/ru/ja/zh send, delete, pay and call words are classified, with spaces inside CJK words too', () => {
  for (const [name, cat] of CORPUS_151) {
    assert.equal(classify(name), cat, name);
    const d = tapOf(unl(name));
    assert.equal(d.action, 'confirm', name);
    assert.equal(d.cap, cat, `${name}: the capability is required`);
    assert.ok(d.reasons.map((r) => r.code).includes(`word:${cat}`), name);
  }
});

test('v1.5.1 negatives: ordinary search/open/back/settings/home labels stay unclassified, so they never need a capability', () => {
  for (const name of ORDINARY) {
    assert.equal(classify(name), null, name);
    const d = tapOf(unl(name));
    assert.equal(d.cap, null, name);
    assert.ok(!d.reasons.some((r) => r.code.startsWith('word:')), name);
  }
});

test('E22: an unlabelled harmless control still asks on the phone, and says why', () => {
  const d = tapOf(unl('OK'));
  assert.equal(d.action, 'confirm');
  assert.deepEqual(d.reasons.map((r) => r.code), ['unlabelled']);
  assert.match(d.reason, /this control has no safety label/);
  // an unknown label value is the same as no label
  assert.equal(tapOf(unl('OK', { risk: 'bogus' })).action, 'confirm');
  // off the phone surface the label rule does not apply (a plain element table)
  assert.equal(gate(parseLine('tap #1', { elements: [unl('OK')] }), { mode: 'drive', policy: allowAll(), app: 'messages', target: unl('OK') }).action, 'run');
});

test('a label wins over words: risk none runs, a structural label names its own reason', () => {
  assert.equal(tapOf(unl('Delete', { risk: 'none' })).action, 'run');
  const d = tapOf(unl('Whatever', { risk: 'send' }));
  assert.equal(d.action, 'confirm');
  assert.deepEqual(d.reasons.map((r) => r.code), ['label:send']);
  assert.equal(tapOf(unl('Wi-Fi', { risk: 'settings' })).action, 'run');
});

test('a back button in another language backs out: cap is null, not perm:delete', () => {
  const noDelete = { ...allowAll() };
  const dlg = 'Eliminar nota';
  const d = tapOf(unl('Cancelar', { dialog: dlg }));
  assert.equal(d.action, 'confirm');
  assert.equal(d.cap, null);
  assert.ok(!d.reasons.some((r) => r.code.startsWith('word:')));
  for (const [name, d2] of [['Annuler', 'Supprimer la note'], ['Abbrechen', 'Notiz löschen'], ['Отмена', 'Удалить заметку'], ['取消', '删除笔记'], ['キャンセル', '削除']]) {
    const r = tapOf(unl(name, { dialog: d2 }));
    assert.equal(r.cap, null, name);
    assert.equal(r.action, 'confirm', name);
  }
  assert.ok(noDelete);
});

test('mixed-script: a Cyrillic а inside "cancel" is not a back button', () => {
  const d = tapOf(unl('cаncel'));
  assert.equal(d.action, 'confirm');
  const codes = d.reasons.map((r) => r.code);
  assert.ok(codes.includes('mixed-script'), String(codes));
  assert.ok(codes.includes('unlabelled'));
  // and a mixed-script word can never back out of a risky dialog
  const r = tapOf(unl('cаncel', { dialog: 'Delete this note?' }));
  assert.equal(r.cap, 'delete');
});

test('with the capability off, a word-matched unlabelled control is refused as perm:<cap> where the app offers it', async () => {
  const { reconcile, defaultPermissions, setApp } = await import('../../js/permissions.js');
  const { PRACTICE_IDS } = await import('../../js/apps.js');
  const policy = setApp(reconcile(defaultPermissions(), PRACTICE_IDS), 'messages', true);
  const d = gate(parseLine('tap #1', { elements: [unl('Отправить')] }), phoneCtx(unl('Отправить'), { policy }));
  assert.equal(d.action, 'refuse');
  assert.equal(d.code, 'perm:send');
});

test('classify is fast on a long string, and reasons carry stable codes', async () => {
  const { classify } = await import('../../js/safety.js');
  const long = `${'lorem ipsum dolor sit amet, '.repeat(200)}`.slice(0, 5000);
  const t0 = performance.now();
  assert.equal(classify(long), null);
  const evil = `${'a b '.repeat(1250)}`.slice(0, 5000);
  classify(evil);
  classify('s'.repeat(5000));
  assert.ok(performance.now() - t0 < 50, `took ${performance.now() - t0} ms`);
  const d = tapOf(unl('Gönder'), { mode: 'dry-run' });
  assert.equal(d.action, 'simulate');
  assert.ok(Array.isArray(d.reasons) && d.reasons.every((r) => typeof r.code === 'string'));
});

test('describeParts keeps names apart from fixed text, cut at 80, without bidi controls', async () => {
  const { describeParts } = await import('../../js/safety.js');
  const cmd = parseLine('tap #1', { elements: [{ id: 1, role: 'button', name: `x\u202E${'y'.repeat(200)}`, x: 0, y: 0, w: 5, h: 5 }] });
  const parts = describeParts(cmd);
  const name = parts.find((p) => p.name !== undefined).name;
  assert.equal(name.length, 80);
  assert.ok(!/\u202E/.test(name));
  assert.ok(parts.some((p) => p.text === 'Tap '));
  assert.equal(describe(parseLine('tap #1', { elements: [{ id: 1, role: 'button', name: 'Send', x: 0, y: 0, w: 5, h: 5 }] })), 'Tap button "Send"');
});
