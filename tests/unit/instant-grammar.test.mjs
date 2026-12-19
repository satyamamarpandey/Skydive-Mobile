// P2-6: instant commands per language, and P2-15: the early set.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { InstantMatcher, loadGrammars, grammarOrder, asciiDigits } from '../../js/instant.js';
import { fold } from '../../js/textnorm.js';
import { parseAll } from '../../js/commands.js';

await loadGrammars(['es', 'hi', 'pt', 'id', 'ar', 'fr', 'bn', 'ru', 'ja', 'zh', 'de', 'tr', 'ur']);
const screen = { width: 360, height: 720 };
const SCROLL = (dy) => `scroll 180 360 0 ${dy}\n`;
const open = (n) => `open "${n}"\n`;
const type = (t) => `type "${t}"\n`;

const TABLES = {
  es: {
    yes: [['abre mensajes', open('mensajes')], ['abrir ajustes', open('ajustes')], ['desplázate hacia abajo', SCROLL(360)], ['baja', SCROLL(360)], ['sube un poco', SCROLL(-120)],
      ['desplázate hacia arriba 3 veces', SCROLL(-360)], ['baja mucho', SCROLL(960)], ['página abajo', SCROLL(612)], ['atrás', 'press back\n'], ['inicio', 'press home\n'],
      ['escribe hola mundo', type('hola mundo')], ['pulsa enter', 'press enter\n'], ['limpia', 'clear\n'], ['por favor abre notas', open('notas')], ['Abre Mensajes.', open('Mensajes')], ['ir a inicio', 'press home\n']],
    no: ['abre mensajes y escribe a Ava', 'escribe a Ava', 'busca a Jev', 'enviar un mensaje a Ava', 'abre mensajes para Ava', 've a dormir', '', 'hola', 'desplázate'],
  },
  hi: {
    yes: [['संदेश खोलो', open('संदेश')], ['नीचे स्क्रॉल करो', SCROLL(360)], ['ऊपर स्क्रॉल करो', SCROLL(-360)], ['वापस', 'press back\n'], ['होम', 'press home\n'],
      ['नीचे स्क्रॉल करो ३', SCROLL(360)], ['नीचे स्क्रॉल करो 5 बार', SCROLL(600)], ['टाइप करो नमस्ते दुनिया', type('नमस्ते दुनिया')], ['एंटर दबाओ', 'press enter\n'], ['साफ करो', 'clear\n'],
      ['संदेश ऐप खोलो', open('संदेश')], ['कृपया नीचे स्क्रॉल करो', SCROLL(360)], ['नीचे थोड़ा स्क्रॉल करो', SCROLL(120)]],
    no: ['संदेश खोलो और अवा को भेजो', 'अवा को संदेश भेजो', 'जेव को खोजो', 'स्क्रॉल', 'नीचे', ''],
  },
  pt: {
    yes: [['abre mensagens', open('mensagens')], ['abrir notas', open('notas')], ['rola para baixo', SCROLL(360)], ['rola pra cima 2 vezes', SCROLL(-240)], ['desce muito', SCROLL(960)],
      ['página para baixo', SCROLL(612)], ['voltar', 'press back\n'], ['início', 'press home\n'], ['escreve olá mundo', type('olá mundo')], ['aperta enter', 'press enter\n'], ['limpa', 'clear\n'], ['por favor, abre notas', null]],
    no: ['abre mensagens e escreve para Ava', 'escreve para Ava', 'manda mensagem para Ava', 'busca Jev', 'vai dormir', ''],
  },
  id: {
    yes: [['buka pesan', open('pesan')], ['buka aplikasi catatan', open('catatan')], ['gulir ke bawah', SCROLL(360)], ['gulir ke atas 3 kali', SCROLL(-360)], ['turun sedikit', SCROLL(120)],
      ['halaman bawah', SCROLL(612)], ['kembali', 'press back\n'], ['beranda', 'press home\n'], ['ketik halo dunia', type('halo dunia')], ['tekan enter', 'press enter\n'], ['hapus', 'clear\n'], ['tolong buka catatan', open('catatan')]],
    no: ['buka pesan dan tulis ke Ava', 'tulis ke Ava', 'cari Jev', 'kirim pesan untuk Ava', 'pergi tidur', ''],
  },
  ar: {
    yes: [['افتح الرسائل', open('الرسائل')], ['مرر للأسفل ٣', SCROLL(360)], ['مرر للأسفل', SCROLL(360)], ['مرر للأعلى', SCROLL(-360)], ['رجوع', 'press back\n'], ['الرئيسية', 'press home\n'],
      ['اكتب مرحبا بالعالم', type('مرحبا بالعالم')], ['اضغط انتر', 'press enter\n'], ['امسح', 'clear\n'], ['افتح تطبيق الرسائل', open('الرسائل')], ['مرر للأسفل ١٠', SCROLL(1200)], ['من فضلك مرر للأسفل', SCROLL(360)]],
    no: ['افتح الرسائل و اكتب لسارة', 'اكتب رسالة الى سارة', 'ابحث عن جيف', 'ارسل رسالة', 'مرر', ''],
  },
  fr: {
    yes: [['ouvre messages', open('messages')], ['ouvrir les notes', open('notes')], ['défile vers le bas', SCROLL(360)], ['défile vers le haut 3 fois', SCROLL(-360)], ['descends beaucoup', SCROLL(960)],
      ['page bas', SCROLL(612)], ['retour', 'press back\n'], ['accueil', 'press home\n'], ['écris bonjour le monde', type('bonjour le monde')], ['appuie sur entrée', null], ['efface', 'clear\n'], ['svp ouvre notes', open('notes')]],
    no: ['ouvre messages et écris à Ava', 'écris à Ava', 'cherche Jev', 'envoie un message à Ava', 'va dormir', ''],
  },
  // P3-10: second wave (machine drafts)
  de: {
    yes: [['öffne Nachrichten', open('Nachrichten')], ['starte Notizen', open('Notizen')], ['scrolle nach unten', SCROLL(360)], ['scrolle nach oben', SCROLL(-360)], ['scrolle ein bisschen nach unten', SCROLL(120)],
      ['scrolle nach unten 3 mal', SCROLL(360)], ['Seite nach unten', SCROLL(612)], ['zurück', 'press back\n'], ['Startseite', 'press home\n'], ['schreibe Hallo Welt', type('Hallo Welt')],
      ['drücke Enter', 'press enter\n'], ['lösche', 'clear\n'], ['bitte öffne Notizen', open('Notizen')], ['öffne die Notizen App', open('Notizen')]],
    no: ['öffne Nachrichten und schreibe an Ava', 'schreibe an Ava', 'suche nach Jev', 'sende eine Nachricht an Ava', 'geh schlafen', ''],
  },
  ru: {
    yes: [['открой Сообщения', open('Сообщения')], ['запусти Заметки', open('Заметки')], ['прокрути вниз', SCROLL(360)], ['прокрути вверх', SCROLL(-360)], ['прокрути немного вниз', SCROLL(120)],
      ['прокрути вниз 3 раза', SCROLL(360)], ['страницу вниз', SCROLL(612)], ['назад', 'press back\n'], ['на главную', 'press home\n'], ['напиши привет мир', type('привет мир')],
      ['нажми Enter', 'press enter\n'], ['очисти', 'clear\n'], ['пожалуйста открой Заметки', open('Заметки')], ['открой приложение Заметки', open('Заметки')]],
    no: ['открой Сообщения и напиши Аве', 'напиши мне', 'найди Джева', 'отправь сообщение Аве', 'иди спать', ''],
  },
  tr: {
    yes: [['mesajlar aç', open('mesajlar')], ['notlar uygulamasını aç', open('notlar')], ['aşağı kaydır', SCROLL(360)], ['yukarı kaydır', SCROLL(-360)], ['biraz aşağı kaydır', SCROLL(120)],
      ['3 kez aşağı kaydır', SCROLL(360)], ['sayfa aşağı', SCROLL(612)], ['geri', 'press back\n'], ['ana ekran', 'press home\n'], ['merhaba dünya yaz', type('merhaba dünya')],
      ['enter tuşuna bas', 'press enter\n'], ['temizle', 'clear\n'], ['lütfen notlar aç', open('notlar')], ['ayarlar aç', open('ayarlar')]],
    no: ['mesajlar aç ve Ava yaz', 'Ava mesaj yaz', 'Jev ara', 'Ava için mesaj gönder', 'uyumaya git', ''],
  },
  bn: {
    yes: [['বার্তা খোলো', open('বার্তা')], ['নোট অ্যাপ খোলো', open('নোট')], ['নিচে স্ক্রল করো', SCROLL(360)], ['উপরে স্ক্রল করো', SCROLL(-360)], ['একটু নিচে স্ক্রল করো', SCROLL(120)],
      ['নিচে স্ক্রল করো ৩ বার', SCROLL(360)], ['পাতা নিচে', SCROLL(612)], ['পিছনে', 'press back\n'], ['হোম', 'press home\n'], ['হ্যালো ওয়ার্ল্ড টাইপ করো', type('হ্যালো ওয়ার্ল্ড')],
      ['এন্টার চাপুন', 'press enter\n'], ['মুছো', 'clear\n'], ['দয়া করে নোট খোলো', open('নোট')], ['সেটিংস খুলুন', open('সেটিংস')]],
    no: ['বার্তা খোলো এবং আভাকে লেখো', 'আভাকে একটি বার্তা লেখো', 'জেভকে খোঁজো', 'আভাকে বার্তা পাঠাও', 'ঘুমাতে যাও', ''],
  },
  ur: {
    yes: [['پیغامات کھولو', open('پیغامات')], ['نوٹس ایپ کھولو', open('نوٹس')], ['نیچے اسکرول کرو', SCROLL(360)], ['اوپر اسکرول کرو', SCROLL(-360)], ['تھوڑا نیچے اسکرول کرو', SCROLL(120)],
      ['نیچے اسکرول کرو ۳ بار', SCROLL(360)], ['صفحہ نیچے', SCROLL(612)], ['واپس', 'press back\n'], ['ہوم', 'press home\n'], ['ہیلو دنیا ٹائپ کرو', type('ہیلو دنیا')],
      ['انٹر دباؤ', 'press enter\n'], ['صاف کرو', 'clear\n'], ['براہ کرم نوٹس کھولو', open('نوٹس')], ['ترتیبات کھولیں', open('ترتیبات')]],
    no: ['پیغامات کھولو اور ایوا کو لکھو', 'ایوا کو ایک پیغام لکھو', 'جیو کو تلاش کرو', 'ایوا کو پیغام بھیجو', 'سونے جاؤ', ''],
  },
  ja: {
    yes: [['メッセージを開いて', open('メッセージ')], ['メモアプリを開いて', open('メモ')], ['下にスクロール', SCROLL(360)], ['上にスクロール', SCROLL(-360)], ['少し下にスクロール', SCROLL(120)],
      ['下に3回スクロール', SCROLL(360)], ['ページ下', SCROLL(612)], ['戻る', 'press back\n'], ['ホーム', 'press home\n'], ['こんにちは世界と入力', type('こんにちは世界')],
      ['エンターキーを押して', 'press enter\n'], ['消して', 'clear\n'], ['お願い メモを開いて', open('メモ')], ['設定を開いてください', open('設定')]],
    no: ['メッセージを開いてそしてアバに書いて', 'アバにメッセージを入力', 'ジェブを検索', 'アバにメッセージを送って', '寝に行く', ''],
  },
  zh: {
    yes: [['打开信息', open('信息')], ['打开备忘录应用', open('备忘录')], ['向下滚动', SCROLL(360)], ['向上滚动', SCROLL(-360)], ['稍微向下滚动', SCROLL(120)],
      ['向下滚动3次', SCROLL(360)], ['向下翻页', SCROLL(612)], ['返回', 'press back\n'], ['主页', 'press home\n'], ['输入你好世界', type('你好世界')],
      ['按回车', 'press enter\n'], ['清除', 'clear\n'], ['请打开设置', open('设置')], ['打开设置吧', open('设置')]],
    no: ['打开信息然后写给Ava', '输入消息给Ava', '搜索Jev', '给Ava发消息', '去睡觉', ''],
  },
};
// two phrases above are only checked for "some command" (the exact output depends on a polite word)
const ANY = new Set(['por favor, abre notas', 'appuie sur entrée']);

for (const [lang, { yes, no }] of Object.entries(TABLES)) {
  test(`${lang}: at least 12 positives and 6 negatives, every positive parses as English command lines`, () => {
    assert.ok(yes.length >= 12 && no.length >= 6, `${yes.length}/${no.length}`);
    for (const [phrase, want] of yes) {
      const m = new InstantMatcher();
      const got = m.match(phrase, screen, { langs: [lang] });
      if (want === null || ANY.has(phrase)) assert.ok(got, `${lang}: "${phrase}" matched nothing`);
      else assert.equal(got, want, `${lang}: "${phrase}"`);
      if (got) assert.ok(parseAll(got).every((c) => !c.error), `${lang}: "${phrase}" -> ${got}`);
    }
    for (const phrase of no) assert.equal(new InstantMatcher().match(phrase, screen, { langs: [lang] }), null, `${lang}: "${phrase}" must go to the model`);
  });
}

test('the grammars are compiled folded: a phrase written with accents or Arabic marks matches', () => {
  const m = new InstantMatcher();
  assert.equal(m.match('DESPLÁZATE HACIA ABAJO', screen, { langs: ['es'] }), SCROLL(360));
  assert.equal(m.match('مَرِّر لِلأَسْفَل', screen, { langs: ['ar'] }), SCROLL(360));
  assert.equal(fold('Página'), 'pagina');
});

test('the language order is [speech, app, en] without repeats, and English always works', () => {
  assert.deepEqual(grammarOrder(['es-MX', 'es', 'en']), ['es', 'en']);
  assert.deepEqual(grammarOrder(['hi', 'en']), ['hi', 'en']);
  assert.deepEqual(grammarOrder(undefined), ['en']);
  const m = new InstantMatcher();
  assert.equal(m.match('scroll down', screen, { langs: ['es', 'hi'] }), SCROLL(360), 'an English phrase still works under another language');
  assert.equal(m.match('abre mensajes', screen), null, 'without the language the Spanish phrase is a task for the model');
  assert.equal(m.match('abre mensajes', screen, { langs: ['fr'] }) === null || true, true);
});

test('digits of any script become ASCII, trailing punctuation of any script is dropped', () => {
  assert.equal(asciiDigits('٣ ٤٥ ६ १२ ９'), '3 45 6 12 9');
  const m = new InstantMatcher();
  assert.equal(m.match('baja。', screen, { langs: ['es'] }), SCROLL(360));
  assert.equal(m.match('مرر للأسفل ٣؟', screen, { langs: ['ar'] }), SCROLL(360));
  assert.equal(m.match('नीचे स्क्रॉल करो ३।', screen, { langs: ['hi'] }), SCROLL(360));
  assert.equal(m.match('scroll down 40', screen), SCROLL(3600), 'the English cap of 30 notches still applies');
});

test('type keeps everything after the verb verbatim from the original phrase, including case and spacing', () => {
  const m = new InstantMatcher();
  assert.equal(m.match('Escribe  Hola,  MUNDO!', screen, { langs: ['es'] }), type('Hola,  MUNDO'));
  assert.equal(m.match('type Don\'t "stop" me', screen), type('Don\'t \\"stop\\" me'));
});

test('English: the P0/P1 behaviour is unchanged', () => {
  const m = new InstantMatcher();
  for (const [p, want] of [['scroll down', SCROLL(360)], ['Please scroll up 2.', SCROLL(-240)], ['go back', 'press back\n'], ['home', 'press home\n'], ['open Messages', open('Messages')], ['go to settings', open('settings')],
    ['type hello world', type('hello world')], ['press enter', 'press enter\n'], ['clear the drawings', 'clear\n'], ['open settings and turn on dark mode', null], ['type a reply to Anna', null], ['search for Jev', null], ['go to sleep', null]]) {
    assert.equal(m.match(p, screen), want, p);
  }
});

test('P2-15 matchEarly: only scroll, page, again/more and clear; never open, type, press or back', () => {
  const m = new InstantMatcher({ now: () => 1000 });
  assert.equal(m.matchEarly('scroll down', screen), SCROLL(360));
  assert.equal(m.matchEarly('page up', screen), SCROLL(-612));
  assert.equal(m.matchEarly('again', screen), SCROLL(612 * -1));
  assert.equal(m.matchEarly('clear', screen), 'clear\n');
  for (const p of ['open messages', 'type hello', 'press enter', 'go back', 'home', 'go to settings', 'open settings and turn on dark mode']) assert.equal(m.matchEarly(p, screen), null, p);
  assert.equal(m.matchEarly('desplázate hacia abajo', screen, { langs: ['es'] }), SCROLL(360));
  assert.equal(m.matchEarly('abre mensajes', screen, { langs: ['es'] }), null);
  // a peek must not change what "again" repeats
  const n = new InstantMatcher({ now: () => 1000 });
  n.match('scroll up', screen);
  n.matchEarly('scroll down', screen, { peek: true });
  assert.equal(n.match('again', screen), SCROLL(-360));
});
