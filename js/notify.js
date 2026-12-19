// "Finished in the background" (P3-7, I10). When a run ends, or a confirmation starts waiting, while the page is hidden:
// the app badge is set and, if the person turned the setting on and the browser allows it, one notification is shown.
// The words are fixed and localised: never the task, an answer, model text or anything from an app. Clicking the
// notification only focuses or opens the app (sw.js); it carries no data and starts nothing.

export const TAG = 'updraft-run';

/** Is the notification feature there at all? Used to remove the Settings switch when it is not. */
export function notifySupported(env = globalThis) {
  try {
    return typeof env.Notification === 'function' && !!env.navigator && 'serviceWorker' in env.navigator
      && typeof env.ServiceWorkerRegistration === 'function' && 'showNotification' in env.ServiceWorkerRegistration.prototype;
  } catch { return false; }
}

/**
 * deps: { doc, nav, env (window-like with Notification), getRegistration(), enabled() (the setting), t(key) }
 * Methods: runEnded(ok), waiting(), clear().
 */
export function createNotifier({ doc = globalThis.document, nav = globalThis.navigator, env = globalThis, getRegistration, enabled = () => false, t }) {
  const badge = (on) => {
    try {
      if (on) nav.setAppBadge?.(1)?.catch?.(() => {});
      else nav.clearAppBadge?.()?.catch?.(() => {});
    } catch { /* no badge here */ }
  };
  const show = async (key) => {
    badge(true);
    try {
      if (!enabled() || !notifySupported(env) || env.Notification.permission !== 'granted') return false;
      const reg = await getRegistration();
      if (!reg) return false;
      await reg.showNotification('Updraft', { body: t(key), tag: TAG, renotify: false });
      return true;
    } catch { return false; }
  };
  return {
    runEnded(ok) { return doc.hidden ? show(ok ? 'notify.finished' : 'notify.stopped') : Promise.resolve(false); },
    waiting() { return doc.hidden ? show('notify.waiting') : Promise.resolve(false); },
    async clear() {
      badge(false);
      try {
        const reg = await getRegistration?.();
        for (const n of (await reg?.getNotifications?.({ tag: TAG })) || []) n.close();
      } catch { /* nothing to close */ }
    },
  };
}
