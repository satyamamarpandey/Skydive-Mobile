// Service worker: the app shell works offline once installed. Model requests
// go straight to the network (they are cross-origin and never cached).

const VERSION = '1.0.0';
const CACHE = `updraft-shell-${VERSION}`;
const SHELL = [
  './',
  './index.html',
  './manifest.webmanifest',
  './css/app.css',
  './js/app.js',
  './js/agent.js',
  './js/commands.js',
  './js/demo.js',
  './js/install.js',
  './js/instant.js',
  './js/overlay.js',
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

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE).then((c) => c.addAll(SHELL)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) => Promise.all(keys.filter((k) => k.startsWith('updraft-shell-') && k !== CACHE).map((k) => caches.delete(k))))
      .then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (event) => {
  const req = event.request;
  const url = new URL(req.url);

  // Web Share Target: keep the shared image, then open the app on it.
  if (req.method === 'POST' && url.origin === location.origin && url.pathname.endsWith('/share')) {
    event.respondWith(
      (async () => {
        try {
          const form = await req.formData();
          const file = form.get('image');
          if (file && typeof file !== 'string') {
            const c = await caches.open('updraft-share');
            await c.put('shared-image', new Response(file, { headers: { 'content-type': file.type || 'image/png' } }));
          }
        } catch { /* nothing shared */ }
        return Response.redirect('./?shared=1', 303);
      })(),
    );
    return;
  }

  if (req.method !== 'GET' || url.origin !== location.origin) return;

  // Pages: network first so updates arrive, cache when offline.
  if (req.mode === 'navigate') {
    event.respondWith(
      fetch(req)
        .then((res) => {
          const copy = res.clone();
          caches.open(CACHE).then((c) => c.put('./index.html', copy));
          return res;
        })
        .catch(() => caches.match('./index.html')),
    );
    return;
  }

  // Assets: cache first, then network (and keep a copy).
  event.respondWith(
    caches.match(req, { ignoreSearch: true }).then(
      (hit) =>
        hit ||
        fetch(req).then((res) => {
          if (res.ok) {
            const copy = res.clone();
            caches.open(CACHE).then((c) => c.put(req, copy));
          }
          return res;
        }),
    ),
  );
});
