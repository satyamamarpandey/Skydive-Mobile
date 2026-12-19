// KILL SWITCH. Rehearsed, not deployed. To use it, publish this file as /sw.js
// (see docs/INCIDENT.md). Browsers check sw.js for a new version on every visit and
// when the page asks, so every installed copy replaces its worker with this one,
// which deletes every cache, unregisters itself and reloads the open windows.
// The next load comes from the network, with no worker at all.

self.addEventListener('install', () => {
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    (async () => {
      for (const key of await caches.keys()) await caches.delete(key);
      const clients = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
      await self.registration.unregister();
      for (const client of clients) {
        try { await client.navigate(client.url); } catch { /* a window that is gone */ }
      }
    })(),
  );
});
