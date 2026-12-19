// Service worker: the app shell works offline once installed. Model requests
// go straight to the network (they are cross-origin and never cached).

const VERSION = '1.2.0';
const CACHE = `updraft-shell-${VERSION}`;
const SHARE_CACHE = 'updraft-share';
const SHARE_MAX_AGE_MS = 10 * 60 * 1000;
const SHARE_MAX_BYTES = 20 * 1024 * 1024;
const SHELL = [
  './',
  './index.html',
  './manifest.webmanifest',
  './css/app.css',
  './js/agent.js',
  './js/app.js',
  './js/apps.js',
  './js/audit.js',
  './js/commands.js',
  './js/demo.js',
  './js/install.js',
  './js/instant.js',
  './js/markdown.js',
  './js/origin.js',
  './js/overlay.js',
  './js/permissions-ui.js',
  './js/permissions.js',
  './js/prompt.js',
  './js/providers.js',
  './js/safety.js',
  './js/sandbox.js',
  './js/store.js',
  './js/voice.js',
  './icons/icon.svg',
  './icons/icon-192.png',
  './icons/icon-512.png',
  './icons/maskable-512.png',
  './icons/apple-touch-icon.png',
];

async function dropOldShares() {
  const c = await caches.open(SHARE_CACHE);
  for (const req of await c.keys()) {
    const res = await c.match(req);
    const at = Number(res?.headers.get('x-shared-at') || 0);
    if (!at || Date.now() - at > SHARE_MAX_AGE_MS) await c.delete(req);
  }
}

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE).then((c) => c.addAll(SHELL)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) => Promise.all(keys.filter((k) => k.startsWith('updraft-shell-') && k !== CACHE).map((k) => caches.delete(k))))
      .then(() => dropOldShares())
      .then(() => self.clients.claim()),
  );
});

// Only a good HTML page at the app's own address may replace the offline shell.
function isShellPage(url, res) {
  if (!res || !res.ok || res.type !== 'basic') return false;
  if (!(res.headers.get('content-type') || '').toLowerCase().startsWith('text/html')) return false;
  return isShellUrl(url);
}

// The app's own address. Any other path in scope is not the app.
function isShellUrl(url) {
  const root = new URL('./', self.registration.scope).pathname;
  return url.pathname === root || url.pathname === `${root}index.html`;
}

self.addEventListener('fetch', (event) => {
  const req = event.request;
  const url = new URL(req.url);

  // Web Share Target: keep the shared image (images only, up to 20 MB), then open the app on it.
  if (req.method === 'POST' && url.origin === location.origin && url.pathname.endsWith('/share')) {
    event.respondWith(
      (async () => {
        try {
          const form = await req.formData();
          const file = form.get('image');
          if (file && typeof file !== 'string' && /^image\//.test(file.type || '') && file.size <= SHARE_MAX_BYTES) {
            const c = await caches.open(SHARE_CACHE);
            await c.put('shared-image', new Response(file, { headers: { 'content-type': file.type, 'x-shared-at': String(Date.now()) } }));
          }
        } catch { /* nothing shared */ }
        return Response.redirect('./?shared=1', 303);
      })(),
    );
    return;
  }

  if (req.method !== 'GET' || url.origin !== location.origin) return;

  // Pages: the cached shell at once (stale-while-revalidate); the network only when there is none.
  // Only for the app's own address: other paths go to the network untouched, and the shell
  // is read from this version's cache only, never from another cache on the origin.
  if (req.mode === 'navigate') {
    if (!isShellUrl(url)) return;
    event.respondWith(
      (async () => {
        const cached = await (await caches.open(CACHE)).match('./index.html');
        const refresh = fetch(req)
          .then(async (res) => {
            if (isShellPage(url, res)) {
              const c = await caches.open(CACHE);
              await c.put('./index.html', res.clone());
            }
            return res;
          })
          .catch(() => null);
        if (cached) {
          event.waitUntil(refresh);
          return cached;
        }
        return (await refresh) || Response.error();
      })(),
    );
    return;
  }

  // Assets: stale-while-revalidate, so a deploy reaches the next load.
  event.respondWith(
    caches.open(CACHE).then(async (cache) => {
      const hit = await cache.match(req, { ignoreSearch: true });
      const refresh = fetch(req)
        .then((res) => {
          if (res.ok && res.type === 'basic') cache.put(req, res.clone());
          return res;
        })
        .catch(() => null);
      if (hit) {
        event.waitUntil(refresh);
        return hit;
      }
      return (await refresh) || Response.error();
    }),
  );
});
