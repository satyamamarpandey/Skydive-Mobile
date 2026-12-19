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

const DESKTOP = new Set(['desktop', 'desktop-firefox', 'mac-safari']);

/** Screen capture (P3-2): the browser can do it and the device is a desktop one. Anything else: the control is not in the page. */
export function captureSupported({ mediaDevices = globalThis.navigator?.mediaDevices, platformName = platform() } = {}) {
  return typeof mediaDevices?.getDisplayMedia === 'function' && DESKTOP.has(platformName);
}

/** P3-8: true only when the browser says it can do the WebAuthn PRF extension. Anything else (no API, a throw, false) is false. */
export async function passkeySupported(PKC = globalThis.PublicKeyCredential) {
  try {
    if (!PKC || typeof PKC.getClientCapabilities !== 'function') return false;
    const caps = await PKC.getClientCapabilities();
    return !!caps && caps['extension:prf'] === true;
  } catch { return false; }
}

// Keys into the catalogs: t('install.<platform>.<n>').
export const STEPS = {
  ios: ['install.ios.1', 'install.ios.2', 'install.ios.3'],
  android: ['install.android.1', 'install.android.2', 'install.android.3'],
  samsung: ['install.samsung.1', 'install.samsung.2'],
  'android-firefox': ['install.android-firefox.1', 'install.android-firefox.2'],
  'mac-safari': ['install.mac-safari.1', 'install.mac-safari.2'],
  'desktop-firefox': ['install.desktop-firefox.1', 'install.desktop-firefox.2'],
  desktop: ['install.desktop.1', 'install.desktop.2'],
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
