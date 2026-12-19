// Saved guides, routines and lessons: their sheets, the replay bar and the lesson bar (P3-1, P3-4, P3-5).
// The page loads this module the first time one of them is opened, so none of it (nor js/guides.js and js/lessons.js)
// is fetched or parsed at startup. Everything it needs from the page comes in through `ctx`: it holds no state of the
// page, starts nothing by itself, and has no way to act but the page's own run() (the normal planner, permissions,
// gate, confirmations and consent).

import { createGuideStore, createReplay, exportGuide, importGuide, reencodeImage, linesFromRun, newGuideId, LIMITS as GUIDE_LIMITS } from './guides.js';
import { renameRoutine, removeRoutine, runRoutine, MAX_NAME } from './routines.js';
import { LESSONS, lessonById, createLessonRunner } from './lessons.js';

const LESSON_KEY = { 'send-message': 'send', 'dark-mode': 'dark', 'write-note': 'note', 'add-to-cart': 'cart', 'find-contact': 'find' };

/**
 * ctx: { $, L, locale(), settings, saveSettings(), say(text, opts), showAnswer(md, opts), agent, perms(), gate, phone,
 *        phoneOverlay, photoOverlay, photo, loadPhoto(file) -> true when the picture loaded, setSurface(name), surface(),
 *        fly() (pointer flight time in ms), run(task, opts), saveGuideBtn }
 */
export function createExtras(ctx) {
  const { $, L, settings, saveSettings, say, agent, phone, phoneOverlay, photoOverlay, photo } = ctx;

  // ---------- a small question sheet (used before removing the oldest saved guide) ----------
  function askQuestion({ title, text, yes }) {
    const dlg = $('question');
    $('question-title').textContent = title;
    $('question-text').textContent = text;
    $('question-yes').textContent = yes;
    dlg.returnValue = '';
    return new Promise((resolve) => {
      dlg.onclose = () => { dlg.onclose = null; resolve(dlg.returnValue === 'yes'); };
      dlg.showModal();
    });
  }
  const openSheet = (id) => { const d = $(id); if (!d.open) d.showModal(); };
  const closeSheet = (id) => { const d = $(id); if (d.open) d.close(); };
  const btn = (key, onclick) => Object.assign(document.createElement('button'), { type: 'button', className: 'pill-btn', textContent: L(key), onclick });

  // ---------- saved guides (P3-1) ----------
  let guideStorePromise = null;
  const guideStore = () => (guideStorePromise ||= import('./idb.js').then((i) => createGuideStore({ kv: i.openKv('updraft', 'guides') })));
  let replay = null;
  let lessonRunner = null;
  function showReplayStep() {
    if (!replay) return;
    $('replay-step').textContent = L('guides.replay.step', { n: replay.index, total: replay.count });
    $('replay-prev').disabled = replay.index <= 0;
    $('replay-next').disabled = replay.index >= replay.count;
  }
  function closeReplay() {
    if (!replay) return;
    replay = null;
    $('replay').hidden = true;
    photoOverlay.clear();
  }
  async function startReplay(guide) {
    if (agent.running) return;
    closeSheet('guides');
    lessonRunner?.stop();
    ctx.setSurface('photo');
    // The saved steps belong to the saved picture only: if it does not load, nothing is replayed over whatever is shown.
    if (!(await ctx.loadPhoto(new File([guide.image], 'guide', { type: guide.image.type }))) || !photo.dataUrl) return;
    photoOverlay.clear();
    $('answer').hidden = true;
    replay = createReplay({
      commands: guide.commands,
      bounds: { width: photo.width, height: photo.height },
      gate: ctx.gate,
      perms: ctx.perms,
      hooks: {
        say: (text) => say(text, { spoken: false }),
        answer: (md) => ctx.showAnswer(md, { spoken: false }),
        show: (cmd) => { const at = photoOverlay.draw(cmd); if (at) photoOverlay.moveTo(at.x, at.y, cmd.args.label || '', ctx.fly()); },
        clear: () => photoOverlay.clear(),
        reset: () => { $('answer').hidden = true; $('bubble').hidden = true; },
      },
    });
    $('replay-note').hidden = !guide.imported; // an imported guide says so, and never starts by itself
    $('replay').hidden = false;
    if (!replay.count) say(L('guides.replay.empty'), { spoken: false });
    showReplayStep();
  }
  $('replay-next').addEventListener('click', () => { replay?.next(); showReplayStep(); });
  $('replay-prev').addEventListener('click', () => { replay?.prev(); showReplayStep(); });
  $('replay-close').addEventListener('click', closeReplay);

  async function renderGuides() {
    const list = $('guides-list');
    const store = await guideStore().catch(() => null);
    const guides = store ? await store.list() : [];
    list.replaceChildren();
    $('guides-empty').hidden = guides.length > 0;
    for (const guide of guides) {
      const li = document.createElement('li');
      const title = Object.assign(document.createElement('span'), { className: 'item-title', textContent: guide.title });
      title.setAttribute('dir', 'auto');
      li.append(title, btn('guides.replay', () => startReplay(guide)));
      li.append(btn('guides.export', async () => {
        try {
          const url = URL.createObjectURL(new Blob([await exportGuide(guide)], { type: 'application/json' }));
          const a = Object.assign(document.createElement('a'), { href: url, download: `${guide.title.replace(/[^\p{L}\p{N}]+/gu, '-').slice(0, 40) || 'guide'}.updraft-guide.json` });
          document.body.append(a);
          a.click();
          a.remove();
          setTimeout(() => URL.revokeObjectURL(url), 2000);
        } catch { $('guides-status').textContent = L('guides.saveFailed'); }
      }));
      li.append(btn('guides.delete', async () => { await store.delete(guide.id); renderGuides(); }));
      if (guide.imported) li.append(Object.assign(document.createElement('small'), { className: 'warn', textContent: L('guides.imported') }));
      list.append(li);
    }
  }
  async function openGuides() {
    $('guides-status').textContent = '';
    await renderGuides();
    openSheet('guides');
  }
  $('guides-close').addEventListener('click', () => closeSheet('guides'));
  const confirmRemoveOldest = (oldest) => askQuestion({ title: L('guides.full.title'), text: L('guides.full.text', { title: oldest.title }), yes: L('guides.full.yes') });
  $('guides-import').addEventListener('change', async (e) => {
    const file = e.target.files[0];
    e.target.value = '';
    if (!file) return;
    const status = $('guides-status');
    try {
      const store = await guideStore();
      if (file.size > GUIDE_LIMITS.importBytes) { status.textContent = L('guides.importBig'); return; }
      const guide = await importGuide(await file.text(), { size: file.size });
      const r = await store.save(guide, { confirmRemove: confirmRemoveOldest });
      status.textContent = r.ok ? L('guides.importDone') : L('guides.saveFailed');
    } catch (err) {
      status.textContent = L(err?.code === 'size' ? 'guides.importBig' : err?.code === 'dimensions' ? 'guides.importDimensions' : err?.code === 'image' ? 'guides.importImage' : 'guides.importBad');
    }
    renderGuides();
  });
  /** Stores the Guide run the page kept ({ dataUrl, app, task, executed }). Only ever called from a press on "Save guide". */
  async function saveGuide(run) {
    if (!run) return false;
    try {
      const store = await guideStore();
      const img = await reencodeImage(run.dataUrl);
      const rec = {
        id: newGuideId(), v: 1, title: run.task.slice(0, GUIDE_LIMITS.title), app: run.app, createdAt: Date.now(), locale: ctx.locale(),
        image: img.blob, commands: linesFromRun(run.executed, img.scale), imported: false,
      };
      const r = await store.save(rec, { confirmRemove: confirmRemoveOldest });
      say(L(r.ok ? 'guides.saved' : 'guides.saveFailed'), { spoken: false });
      if (r.ok) ctx.saveGuideBtn.hidden = true;
      return r.ok;
    } catch { say(L('guides.saveFailed'), { spoken: false }); return false; }
  }

  // ---------- teach-mode lessons (P3-4): the person taps, Updraft points ----------
  function pointAtKey(key, arg) {
    phoneOverlay.clear();
    const el = phone.elements().find((e) => e.key === key && (arg === undefined || e.arg === arg));
    if (!el) return;
    const at = phoneOverlay.draw({ verb: 'box', args: { element: el, label: '', keep: true } });
    if (at) phoneOverlay.moveTo(el.x + el.w / 2, el.y + el.h / 2, '', ctx.fly());
  }
  function hideLesson() {
    $('lesson').hidden = true;
    phoneOverlay.clear();
    phone.onChange = () => {};
  }
  function startLesson(id) {
    if (agent.running) return;
    const lesson = lessonById(id);
    if (!lesson) return;
    closeSheet('lessons');
    closeReplay();
    lessonRunner?.stop();
    ctx.setSurface('phone');
    phone.reset();
    phoneOverlay.clear();
    $('lesson-title').textContent = L(`lesson.${LESSON_KEY[id]}.title`);
    lessonRunner = createLessonRunner({
      lesson,
      getState: () => phone.state,
      say: (key, { n, total }) => {
        $('lesson-text').textContent = L(key);
        $('lesson-step').textContent = L('lessons.step', { n, total });
        $('lesson-next').hidden = !lesson.steps[n - 1].ack;
      },
      point: pointAtKey,
      onComplete: (lid) => {
        if (!settings.lessonsDone.includes(lid)) { settings.lessonsDone.push(lid); saveSettings(); }
        hideLesson();
        lessonRunner = null;
        say(L('lessons.complete'), { spoken: false });
      },
      onStop: () => { hideLesson(); lessonRunner = null; },
    });
    $('lesson').hidden = false;
    phone.onChange = (_p, last) => lessonRunner?.change(last);
    lessonRunner.start();
  }
  $('lesson-next').addEventListener('click', () => lessonRunner?.ack());
  $('lesson-stop').addEventListener('click', () => lessonRunner?.stop());
  function openLessons() {
    const list = $('lessons-list');
    list.replaceChildren();
    for (const l of LESSONS) {
      const done = settings.lessonsDone.includes(l.id);
      const li = document.createElement('li');
      const title = Object.assign(document.createElement('span'), { className: 'item-title', textContent: `${done ? '✓ ' : ''}${L(`lesson.${LESSON_KEY[l.id]}.title`)}` });
      li.append(title, Object.assign(document.createElement('button'), { type: 'button', className: 'pill-btn', textContent: L(done ? 'lessons.again' : 'lessons.start'), onclick: () => startLesson(l.id) }));
      list.append(li);
    }
    openSheet('lessons');
  }
  $('lessons-close').addEventListener('click', () => closeSheet('lessons'));

  // ---------- routines (P3-5): a saved task. Running one is exactly typing it ----------
  function renderRoutines() {
    const list = $('routines-list');
    list.replaceChildren();
    $('routines-empty').hidden = settings.routines.length > 0;
    for (const r of settings.routines) {
      const li = document.createElement('li');
      const title = Object.assign(document.createElement('span'), { className: 'item-title', textContent: r.name });
      title.setAttribute('dir', 'auto');
      const small = Object.assign(document.createElement('small'), { textContent: `${L(`ui.mode.${r.mode}`)} · ${r.task}` });
      small.setAttribute('dir', 'auto');
      li.append(title, btn('routines.run', () => {
        closeSheet('routines');
        if (r.mode !== 'guide' && ctx.surface() !== 'phone') ctx.setSurface('phone');
        runRoutine(r, ctx.run); // the same planner, permissions, gate, confirmations and consent as a typed task
      }));
      li.append(btn('routines.rename', () => {
        const input = Object.assign(document.createElement('input'), { type: 'text', value: r.name, maxLength: MAX_NAME });
        input.setAttribute('aria-label', L('routines.name'));
        const ok = btn('routines.ok', () => { settings.routines = renameRoutine(settings.routines, r.id, input.value); saveSettings(); renderRoutines(); });
        li.replaceChildren(input, ok);
        input.focus();
      }));
      li.append(btn('routines.delete', () => { settings.routines = removeRoutine(settings.routines, r.id); saveSettings(); renderRoutines(); }));
      li.append(small);
      list.append(li);
    }
  }
  function openRoutines() {
    renderRoutines();
    openSheet('routines');
    // A dialog focuses its first control, which here would be a "Run" button: a held Enter (key repeat from the press
    // that opened the sheet) must not start a routine. Focus starts on Close; running one takes a deliberate press.
    $('routines-close').focus();
  }
  $('routines-close').addEventListener('click', () => closeSheet('routines'));

  return {
    openGuides,
    openRoutines,
    openLessons,
    saveGuide,
    closeReplay,
    stopLesson: () => lessonRunner?.stop(),
    /** The app language changed: whatever is open is written again. */
    relabel() {
      if ($('guides').open) renderGuides();
      if ($('routines').open) renderRoutines();
      if ($('lessons').open) openLessons();
      showReplayStep();
    },
  };
}
