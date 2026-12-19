// Teach-mode lessons (P3-4). Five short lessons as data. The PERSON does every tap on the practice phone; the runner
// only watches the phone's state, points at the next control with the overlay, and moves on when a step's check passes.
// It has no way to act: it is never given the phone's execute(), the agent or the gate. Works with every permission off
// and offline, because nothing here asks a model or the agent for anything.

const top = (s) => s.stack[s.stack.length - 1];
const view = (s, app, v) => top(s).app === app && (v === undefined || top(s).view === v);

/**
 * A step: { say (catalog key), point (an element's data-key), arg? (its data-arg), ack?: true (the person presses Next),
 *           done(state, last, base) }.  `last` is { action, arg } of the latest change; `base` is the state when the lesson began.
 */
export const LESSONS = [
  {
    id: 'send-message',
    steps: [
      { say: 'lesson.send.1', point: 'home.app.messages', done: (s) => view(s, 'messages') },
      { say: 'lesson.send.2', point: 'messages.thread', arg: 'Ava Martin', done: (s) => view(s, 'messages', 'thread') && top(s).who === 'Ava Martin' },
      { say: 'lesson.send.3', point: 'messages.composer', done: (s) => (s.drafts['Ava Martin'] || '').trim().length > 0 },
      { say: 'lesson.send.4', point: 'messages.send', done: (s, last, b) => (s.threads['Ava Martin'] || []).filter((m) => m.from === 'me').length > (b.threads['Ava Martin'] || []).filter((m) => m.from === 'me').length },
    ],
  },
  {
    id: 'dark-mode',
    steps: [
      { say: 'lesson.dark.1', point: 'home.app.settings', done: (s) => view(s, 'settings') },
      { say: 'lesson.dark.2', point: 'settings.toggle.dark', done: (s) => s.toggles.dark === true },
    ],
  },
  {
    id: 'write-note',
    steps: [
      { say: 'lesson.note.1', point: 'home.app.notes', done: (s) => view(s, 'notes') },
      { say: 'lesson.note.2', point: 'notes.new', done: (s) => view(s, 'notes', 'edit') },
      { say: 'lesson.note.3', point: 'notes.editor', done: (s) => s.noteDraft.trim().length > 0 },
      { say: 'lesson.note.4', point: 'notes.save', done: (s, last, b) => s.notes.length > b.notes.length },
    ],
  },
  {
    id: 'add-to-cart',
    steps: [
      { say: 'lesson.cart.1', point: 'home.app.shop', done: (s) => view(s, 'shop') },
      { say: 'lesson.cart.2', point: 'shop.add', arg: 'p3', done: (s) => (s.cart.p3 || 0) > 0 },
      { say: 'lesson.cart.3', point: 'shop.cart', done: (s) => view(s, 'shop', 'cart') },
      // The lesson stops before Pay: the person only reads this step and presses Next. Pay is never pointed at as something to press.
      { say: 'lesson.cart.4', point: 'cart.pay', ack: true, done: () => false },
    ],
  },
  {
    id: 'find-contact',
    steps: [
      { say: 'lesson.find.1', point: 'home.app.directory', done: (s) => view(s, 'directory') },
      { say: 'lesson.find.2', point: 'directory.search.field', done: (s) => s.directory.query.trim().length > 0 },
      { say: 'lesson.find.3', point: 'directory.search.button', done: (s) => s.directory.results !== null },
      { say: 'lesson.find.4', point: 'directory.row', done: (s) => view(s, 'directory', 'person') },
    ],
  },
];

export const LESSON_IDS = LESSONS.map((l) => l.id);
export const lessonById = (id) => LESSONS.find((l) => l.id === id) || null;

/**
 * deps: { lesson, getState() (the phone's state), say(key, {n, total}), point(key, arg), onProgress({index, total, step}),
 *         onComplete(id), onStop() }
 * Methods: start(), change(last) (call after every change of the phone), ack(), stop(). No execute, no agent, no gate.
 */
export function createLessonRunner({ lesson, getState, say = () => {}, point = () => {}, onProgress = () => {}, onComplete = () => {}, onStop = () => {} }) {
  let index = 0;
  let base = null;
  let active = false;
  const total = lesson.steps.length;
  const snap = () => structuredClone(getState());
  const show = () => {
    const step = lesson.steps[index];
    say(step.say, { n: index + 1, total });
    point(step.point, step.arg);
    onProgress({ index, total, step });
  };
  const finish = () => { active = false; onComplete(lesson.id); };
  const advance = () => {
    index++;
    if (index >= total) finish(); else show();
  };
  return {
    get active() { return active; },
    get index() { return index; },
    get total() { return total; },
    start() { active = true; index = 0; base = snap(); show(); },
    /** The phone changed (a tap or typing by the person). Moves on over every step that is already done. */
    change(last = null) {
      if (!active) return;
      for (let guard = 0; active && guard < total; guard++) {
        const step = lesson.steps[index];
        if (step.ack || !step.done(getState(), last, base)) break;
        advance();
      }
    },
    /** "Next" on a step that only has to be read. */
    ack() {
      if (active && lesson.steps[index].ack) advance();
    },
    stop() {
      if (!active) return;
      active = false;
      onStop();
    },
  };
}
