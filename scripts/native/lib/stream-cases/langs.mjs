// The 12 (and a few more) cases per language for the 13 languages of docs/REALTIME-VOICE-SPEC.md 11.3 (English is en.mjs). They are built
// from the spoken material of packs.mjs with the arithmetic of the rules written out below, not with the reference: a partial every 250 ms
// from t = 300 (chunk i at t(i)), a tick every 50 ms from 0, runs of 250 (scroll), 300 (back), 900 (open) ms (world.json).
//
//   tier A-now, tail-open        commit at t(k), the chunk after which the instant matcher accepts the phrase
//   tier A-hold, tail-open       commit at t(k) + 150 (a tick)
//   tier A-now, closed at once   (the comma comes with the last word) commit at t(k) + 100
//   tier B, closed, earlyOpen    commit at the chunk that closes it (seen at least twice, 250 ms): t(ic)
//   anything that waits          runs at the final, one after the other, each when the one before it is done
//
// Visible text: a commit caused by an input sees the chunks up to and including that input; one caused by the end of a run (the world
// answers before the next input of the same time) sees the chunks before it.
import { mk, partials, fin, K, TL, NU, CTL, REV, DROP, SD, SU, BACK, HOME } from './util.mjs';
import PACKS from './packs.mjs';

const t = (i) => 300 + 250 * i;
const tf = (n) => t(n - 1) + 250; // the recogniser's final, 250 ms after the last partial
const RUN = { scroll: 250, back: 300, open: 900 };

function build(l, p) {
  const J = p.join;
  const txt = (c, k = c.length - 1) => c.slice(0, k + 1).join(J);
  const T = (chunks, extra = {}) => [...partials(chunks, 300, 250, J), fin(tf(chunks.length), chunks.join(J), extra)];
  const id = (s) => `${l}-${s}`;
  const q = (name) => `open "${name}"`;
  const out = [];
  const OFF = { earlyOpen: false };

  // the second command of "open ... then <scroll>": tier B ran at `tc`; the scroll waits for it
  const afterOpen = (chunks, ic, nAfter, A, tc, early) => {
    const iA = ic + nAfter + A.k; // chunk at which the scroll is complete
    const done1 = tc + RUN.open;
    const fin_ = tf(chunks.length);
    if (!early) return [K(fin_ + RUN.open, 2, txt(A.c), 'scroll', SD, 'final')];
    if (done1 > fin_) return [K(done1, 2, txt(A.c), 'scroll', SD, 'final')];
    if (t(iA) >= done1) return [K(t(iA), 2, txt(A.c, A.k), 'scroll', SD)];
    const visible = chunks.filter((_, i) => t(i) < done1).length; // the run ends before the next input of that time
    const aStart = ic + nAfter;
    return [K(done1, 2, txt(A.c, Math.min(A.c.length, visible - aStart) - 1), 'scroll', SD)];
  };

  // 1 parity: a single tier A-now clause is identical to today
  out.push(mk({ id: id('parity-scroll'), lang: l, inputs: T(p.A.c), expect: [K(t(p.A.k), 1, txt(p.A.c, p.A.k), 'scroll', SD)] }));
  // 2 parity: a single `open` runs at the final only
  for (const early of [true, false]) {
    out.push(mk({ id: id(early ? 'parity-open' : 'parity-open-off'), lang: l, config: { earlyOpen: early }, inputs: T(p.O.c),
      expect: [K(tf(p.O.c.length), 1, txt(p.O.c), 'open', q(p.O.name), 'final')] }));
  }
  // 3 two clauses with the strong connective, tier A first
  {
    const c = [...p.A.c, ...p.conn, ...p.H.c];
    const iH = p.A.c.length + p.conn.length + p.H.k;
    out.push(mk({ id: id('two-strong'), lang: l, inputs: T(c), expect: [K(t(p.A.k), 1, txt(p.A.c, p.A.k), 'scroll', SD), K(t(iH) + 150, 2, txt(p.H.c, p.H.k), 'back', BACK)] }));
  }
  // 3 with open first, once per earlyOpen value
  {
    const c = [...p.O.c, ...p.conn, ...p.A.c];
    const ic = p.O.c.length;
    for (const early of [true, false]) {
      out.push(mk({ id: id(early ? 'open-first-early' : 'open-first-late'), lang: l, config: { earlyOpen: early }, inputs: T(c),
        expect: [early ? K(t(ic), 1, txt(p.O.c), 'open', q(p.O.name)) : K(tf(c.length), 1, txt(p.O.c), 'open', q(p.O.name), 'final'),
          ...afterOpen(c, ic, p.conn.length, p.A, early ? t(ic) : tf(c.length), early)] }));
    }
  }
  // 4 the weak connective: pending until the right side starts like a command (verb-first languages); closes at once after a verb-last verb
  if (p.and) {
    const c = [...p.O.c, ...p.and, ...p.A.c];
    const ic = p.ov ? p.O.c.length : p.O.c.length + p.and.length;
    // where the scroll starts: verb-first, at the first chunk after the connective (the closing chunk itself); verb-last, the closing chunk
    // is the connective, which is part of the next clause only when it is also a command word (Hindi "और")
    const A = p.andIsCommand ? { c: [...p.and, ...p.A.c], k: p.A.k + p.and.length } : p.A;
    const nAfter = p.ov && !p.andIsCommand ? p.and.length : 0;
    out.push(mk({ id: id('weak-pending'), lang: l, inputs: T(c), expect: [K(t(ic), 1, txt(p.O.c), 'open', q(p.O.name)), ...afterOpen(c, ic, nAfter, A, t(ic), true)] }));
  }
  // 5 three parts with a tail: full and play
  {
    const c = [...p.A.c, ...p.conn, ...p.H.c, ...p.conn, ...p.tail];
    const iH = p.A.c.length + p.conn.length + p.H.k;
    const first = [K(t(p.A.k), 1, txt(p.A.c, p.A.k), 'scroll', SD), K(t(iH) + 150, 2, txt(p.H.c, p.H.k), 'back', BACK)];
    out.push(mk({ id: id('three-tail-full'), lang: l, inputs: T(c), expect: [...first, TL(tf(c.length), c.join(J), [SD, BACK])] }));
    out.push(mk({ id: id('three-tail-play'), lang: l, flavor: 'play', inputs: T(c), expect: [...first, NU(tf(c.length), p.tail.join(J), [SD, BACK])] }));
  }
  // 6 the recogniser revises a clause before it committed
  out.push(mk({ id: id('revise-before'), lang: l, inputs: [{ t: 300, k: 'partial', text: txt(p.H.c) }, { t: 400, k: 'partial', text: txt(p.H2.c) }, fin(650, txt(p.H2.c))], expect: [K(550, 1, txt(p.H2.c), 'home', HOME)] }));
  // 7 the recogniser revises a clause after it ran
  out.push(mk({ id: id('revise-after'), lang: l, inputs: [{ t: 300, k: 'partial', text: txt(p.A.c) }, { t: 550, k: 'partial', text: txt(p.A2.c) }, fin(800, txt(p.A2.c))],
    expect: [K(300, 1, txt(p.A.c), 'scroll', SD), REV(550, 1), K(800, 2, txt(p.A2.c), 'scroll', SU, 'final')] }));
  // 8 retract before and after the commit (the comma is written by the recogniser on the word before it)
  {
    const withComma = (c) => [...c.slice(0, -1), `${c[c.length - 1]}${p.comma}`];
    const c1 = [...withComma(p.O.c), `${p.ret}${p.comma}`, ...p.A.c];
    out.push(mk({ id: id('retract-before'), lang: l, config: OFF, inputs: T(c1), expect: [K(t(p.O.c.length + 1 + p.A.k), 3, txt(p.A.c, p.A.k), 'scroll', SD)] }));
    const c2 = [...withComma(p.A.c), `${p.ret}${p.comma}`, ...p.A2.c];
    const closedAtOnce = p.A.k === p.A.c.length - 1;
    out.push(mk({ id: id('retract-after'), lang: l, inputs: T(c2),
      expect: [K(closedAtOnce ? t(p.A.k) + 100 : t(p.A.k), 1, txt(p.A.c, p.A.k), 'scroll', SD), K(t(p.A.c.length + 1 + p.A2.k), 3, txt(p.A2.c, p.A2.k), 'scroll', SU)] }));
  }
  // 9 stop in last-clause position
  {
    const last = p.A.c.length - 1;
    const body = txt(p.A.c);
    const stopText = `${body}${p.comma}${J === '' ? '' : ' '}${p.stop}`;
    out.push(mk({ id: id('stop-last-clause'), lang: l, inputs: [...partials(p.A.c, 300, 250, J), { t: t(last) + 150, k: 'partial', text: stopText }, fin(t(last) + 400, stopText, { rec: 1 })],
      expect: [K(t(p.A.k), 1, txt(p.A.c, p.A.k), 'scroll', SD), CTL(t(last) + 150, 'stop'), DROP(t(last) + 400, 'stale')] }));
  }
  // 10 type with a connective in the typed text
  out.push(mk({ id: id('type-connective'), lang: l, inputs: T(p.ty.c),
    expect: [p.ty.kind === 'type' ? K(tf(p.ty.c.length), 1, p.ty.c.join(J), 'type', `type "${p.ty.text}"`, 'final') : TL(tf(p.ty.c.length), p.ty.c.join(J), [])] }));
  // 11 negation
  {
    const c = p.neg.c;
    const ctl = p.neg.ctl ? [CTL(t(0), 'cancel')] : []; // the negation word is also a cancel word of SpokenControl ("jangan"): alone, it cancels
    if (p.neg.early == null) out.push(mk({ id: id('negation'), lang: l, inputs: T(c), expect: [...ctl, TL(tf(c.length), c.join(J), [])] }));
    else out.push(mk({ id: id('negation'), lang: l, inputs: T(c),
      expect: [K(t(p.neg.early), 1, txt(c, p.neg.early), 'scroll', SD), REV(t(p.neg.at), 1), TL(tf(c.length), c.join(J), [SD])],
      note: 'A verb-last language says the negation after the verb: the scroll is complete (and tier A-now) before the negation is heard, so it runs; the negation then revises the clause. Accepted for the reversible kinds (5.3, K3).' }));
  }
  // 12 the language trap
  out.push(...trap(l, p, T, txt, id, q));
  return out;
}

function trap(l, p, T, txt, id, q) {
  const J = p.join;
  const out = [];
  const tail = (name, c, config) => mk({ id: id(name), lang: l, config, inputs: T(c), expect: [TL(tf(c.length), c.join(J), [])] });
  if (p.trap.nounList) out.push(tail('noun-list', p.trap.nounList));
  if (l === 'zh') {
    out.push(tail('and-inside-word', ['打开', '设置和相机']));
    const c = ['向下', '滚动', '再来', '一次'];
    out.push(mk({ id: id('zai-is-again'), lang: l, inputs: T(c), expect: [K(t(1), 1, '向下滚动', 'scroll', SD), K(t(2), 2, '再来', 'again', SD)],
      note: '"再" is both "then" and the start of "再来" (again): the connective is not dropped when the clause that starts with it is a command.' }));
  }
  if (l === 'ja') {
    out.push(tail('negative-form', ['メールを', '開かないで']));
    out.push(mk({ id: id('te-chain'), lang: l, inputs: T(['メールを', '開いて', '下に', 'スクロールして']),
      expect: [K(t(2), 1, 'メールを開いて', 'open', q('メール')), K(t(2) + 900, 2, '下にスクロールして', 'scroll', SD, 'final')],
      note: 'The te form closes the clause: the cut after "開いて" is made when more text follows.' }));
  }
  if (l === 'tr') {
    out.push(tail('converb', ['ayarlar', 'açıp', 'aşağı', 'kaydır']));
    out.push(tail('negative-suffix', ['ayarlar', 'açma']));
  }
  if (p.trap.chain) {
    const c = [...p.A.c, ...p.conn, ...p.A2.c, ...p.conn, ...p.H.c];
    const i2 = p.A.c.length + p.conn.length + p.A2.k;
    const iH = p.A.c.length + p.conn.length + p.A2.c.length + p.conn.length + p.H.k;
    out.push(mk({ id: id('verb-final-chain'), lang: l, inputs: T(c),
      expect: [K(t(p.A.k), 1, txt(p.A.c, p.A.k), 'scroll', SD), K(t(i2), 2, txt(p.A2.c, p.A2.k), 'scroll', SU), K(t(iH) + 150, 3, txt(p.H.c, p.H.k), 'back', BACK)] }));
  }
  if (l === 'de') {
    const c = ['mach', 'die', 'Einstellungen', 'auf', 'und', 'scrolle', 'runter'];
    out.push(mk({ id: id('frame-open'), lang: l, inputs: T(c),
      expect: [K(t(5), 1, 'mach die Einstellungen auf', 'open', q('Einstellungen')), K(t(5) + 900, 2, 'scrolle runter', 'scroll', SD, 'final')],
      note: 'A frame is incomplete until its second part ("auf"); the weak "und" is pending until "scrolle" starts like a command.' }));
    out.push(tail('frame-then-nicht', ['mach', 'die', 'Einstellungen', 'auf', 'nicht']));
  }
  if (l === 'ar') {
    const c = ['افتح', 'الاعدادات', 'وانزل'];
    out.push(mk({ id: id('prefix-conjunction'), lang: l, inputs: T(c), expect: [K(t(2), 1, 'افتح الاعدادات', 'open', q('الاعدادات')), K(t(2) + 900, 2, 'انزل', 'scroll', SD, 'final')],
      note: 'The written-on "و" of "وانزل" is a boundary because what follows it is a verb of the grammar; the clause starts at "انزل".' }));
  }
  return out;
}

const all = {};
for (const [l, p] of Object.entries(PACKS)) all[l] = build(l, p);
export default all;
