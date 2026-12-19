// P3-7: the service worker's notificationclick closes the notification and focuses or opens the app. It reads nothing from it (I10).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

async function loadWorker({ clients = [], origin = 'https://app.example' } = {}) {
  const src = await readFile(fileURLToPath(new URL('../../sw.js', import.meta.url)), 'utf8');
  const listeners = {};
  const opened = [];
  const self = {
    addEventListener: (n, f) => { listeners[n] = f; },
    registration: { scope: `${origin}/` },
    clients: { matchAll: async () => clients, openWindow: async (u) => { opened.push(u); return {}; }, claim: async () => {} },
    skipWaiting() {},
  };
  const ctx = vm.createContext({ self, location: new URL(`${origin}/sw.js`), URL, caches: {}, fetch: async () => ({}), crypto: {}, btoa, Response: class {}, console });
  vm.runInContext(src, ctx);
  return { listeners, opened };
}
const evt = (extra = {}) => {
  const waited = [];
  let closed = 0;
  const notification = { close() { closed++; } };
  for (const k of ['data', 'title', 'body', 'tag', 'actions']) Object.defineProperty(notification, k, { get() { throw new Error(`the handler read notification.${k}`); } });
  return { e: { notification, action: 'evil', waitUntil: (p) => waited.push(p), ...extra }, waited, closed: () => closed };
};

test('notificationclick with no open window opens the app root, and reads nothing from the notification', async () => {
  const { listeners, opened } = await loadWorker();
  assert.equal(typeof listeners.notificationclick, 'function');
  const { e, waited, closed } = evt();
  listeners.notificationclick(e);
  await Promise.all(waited);
  assert.equal(closed(), 1);
  assert.deepEqual(opened, ['./']);
});

test('notificationclick focuses an open window of this origin and does not open another', async () => {
  let focused = 0;
  const mine = { url: 'https://app.example/?x=1', focus: async () => { focused++; return mine; } };
  const other = { url: 'https://evil.example/', focus: async () => { throw new Error('focused a foreign window'); } };
  const { listeners, opened } = await loadWorker({ clients: [other, mine] });
  const { e, waited, closed } = evt();
  listeners.notificationclick(e);
  await Promise.all(waited);
  assert.deepEqual([closed(), focused, opened.length], [1, 1, 0]);
});

test('the worker source never reads notification data, and never sends a message or navigates from a click', async () => {
  const src = await readFile(fileURLToPath(new URL('../../sw.js', import.meta.url)), 'utf8');
  const handler = /addEventListener\('notificationclick'[\s\S]*?\n\}\);/.exec(src)[0];
  assert.doesNotMatch(handler, /\.data\b|\.action\b|postMessage|\.navigate\(|fetch\(/);
});
