// "Install the app": the web app manifest makes Updraft installable on
// Android, iOS/iPadOS, Windows, macOS, Linux and ChromeOS, with no APK or
// App Store. Chromium browsers offer a one-tap prompt; Safari installs from
// the Share menu; Firefox on Android from its menu.

let deferred = null;
const listeners = new Set();

export function isStandalone() {
  return (
    window.matchMedia?.('(display-mode: standalone)').matches ||
    window.matchMedia?.('(display-mode: fullscreen)').matches ||
    window.navigator.standalone === true
  );
}

export function platform(ua = navigator.userAgent, maxTouch = navigator.maxTouchPoints || 0) {
  if (/iPhone|iPad|iPod/i.test(ua) || (/Macintosh/i.test(ua) && maxTouch > 1)) return 'ios';
  if (/Android/i.test(ua)) return /Firefox/i.test(ua) ? 'android-firefox' : /SamsungBrowser/i.test(ua) ? 'samsung' : 'android';
  if (/Macintosh/i.test(ua) && /Safari/i.test(ua) && !/Chrome|Chromium|Edg/i.test(ua)) return 'mac-safari';
  if (/Firefox/i.test(ua)) return 'desktop-firefox';
  return 'desktop';
}

export const STEPS = {
  ios: ['Open this page in Safari.', 'Tap the Share button (the square with an arrow).', 'Tap "Add to Home Screen", then "Add".'],
  android: ['Tap the ⋮ menu in Chrome.', 'Tap "Install app" (or "Add to Home screen").', 'Tap "Install".'],
  samsung: ['Tap the ≡ menu.', 'Tap "Add page to" → "Home screen".'],
  'android-firefox': ['Tap the ⋮ menu.', 'Tap "Install" (or "Add to Home screen").'],
  'mac-safari': ['In Safari, choose File → "Add to Dock…".', 'Click "Add".'],
  'desktop-firefox': ['Firefox on desktop cannot install web apps yet.', 'Open this page in Chrome, Edge or Safari, then install from the address bar.'],
  desktop: ['Click the install icon at the right of the address bar (or ⋮ menu → "Install Updraft").', 'Click "Install".'],
};

export function initInstall() {
  window.addEventListener('beforeinstallprompt', (e) => {
    e.preventDefault();
    deferred = e;
    listeners.forEach((f) => f());
  });
  window.addEventListener('appinstalled', () => {
    deferred = null;
    listeners.forEach((f) => f());
  });
}

export function canPrompt() {
  return !!deferred;
}

export function onInstallChange(f) {
  listeners.add(f);
}

/** Shows the browser's own install prompt. Resolves to 'accepted', 'dismissed' or 'unavailable'. */
export async function promptInstall() {
  if (!deferred) return 'unavailable';
  const e = deferred;
  deferred = null;
  await e.prompt();
  const choice = await e.userChoice;
  listeners.forEach((f) => f());
  return choice.outcome;
}
