// App registry, capabilities and the real-app catalog. Pure data and pure
// functions: no DOM, so the gate, the store and the practice phone all use
// the same definitions (and the same name resolver).

export const PRACTICE_APPS = [
  { id: 'directory', name: 'Directory', icon: '👥', color: '#4f7cff' },
  { id: 'messages', name: 'Messages', icon: '💬', color: '#22c55e' },
  { id: 'notes', name: 'Notes', icon: '📝', color: '#f59e0b' },
  { id: 'settings', name: 'Settings', icon: '⚙️', color: '#64748b' },
  { id: 'shop', name: 'Shop', icon: '🛍️', color: '#ec4899' },
  { id: 'weather', name: 'Weather', icon: '⛅', color: '#0ea5e9' },
];
export const PRACTICE_IDS = PRACTICE_APPS.map((a) => a.id);

export function appName(id) {
  return PRACTICE_APPS.find((a) => a.id === id)?.name || (id === 'home' ? 'Home screen' : String(id || ''));
}

/** Opens an app by a loose name ("messages", "Settings app", "dir"): id, 'home' or null. */
export function resolveApp(name) {
  const n = String(name ?? '').toLowerCase().replace(/\bapp\b/, '').trim();
  if (/^home( screen)?$/.test(n)) return 'home';
  const apps = PRACTICE_APPS;
  const app =
    apps.find((a) => a.name.toLowerCase() === n || a.id === n) ||
    apps.find((a) => a.name.toLowerCase().startsWith(n) && n.length >= 3) ||
    apps.find((a) => n.length > 0 && n.includes(a.name.toLowerCase())) ||
    (/(contacts?|people|phone ?book)/.test(n) ? apps[0] : null) ||
    (/(sms|chat|texts?)/.test(n) ? apps[1] : null) ||
    (/(store|cart|buy)/.test(n) ? apps[4] : null);
  return app ? app.id : null;
}

export const CAPS = {
  read: { label: 'Read content', desc: 'See the text inside: messages, notes, contact details. It is sent to your model provider.', confirms: false, tier: 'everyday' },
  act: { label: 'Tap, type and scroll', desc: "Use the app's buttons and fields.", confirms: false, tier: 'everyday' },
  settings: { label: 'Change settings', desc: 'Flip switches such as Wi-Fi or Airplane mode.', confirms: false, tier: 'everyday' },
  send: { label: 'Send messages and replies', desc: 'Press Send. Updraft asks you first, every time.', confirms: true, tier: 'high' },
  call: { label: 'Place calls', desc: 'Start a call. Updraft asks you first, every time.', confirms: true, tier: 'high' },
  delete: { label: 'Delete things', desc: 'Delete notes. Updraft asks you first, every time.', confirms: true, tier: 'high' },
  pay: { label: 'Buy and pay', desc: 'Place an order. Updraft asks you first, every time.', confirms: true, tier: 'high' },
  camera: { label: 'Use the camera', desc: 'Attach a photo (simulated). Updraft asks you first, every time.', confirms: true, tier: 'high' },
  microphone: { label: 'Record voice', desc: 'Record a voice message (simulated). Updraft asks you first, every time.', confirms: true, tier: 'high' },
};

export const HIGH_RISK = new Set(Object.keys(CAPS).filter((k) => CAPS[k].tier === 'high'));

export const APP_CAPS = {
  directory: ['read', 'act', 'call'],
  messages: ['read', 'act', 'send', 'camera', 'microphone'],
  notes: ['read', 'act', 'delete'],
  settings: ['act', 'settings'],
  shop: ['act', 'pay'],
  weather: ['act'],
};

export const DEFAULT_ON = {
  directory: ['read', 'act'],
  messages: ['read', 'act'],
  notes: ['read', 'act'],
  settings: ['act', 'settings'],
  shop: ['act'],
  weather: ['act'],
};

export function appOffers(appId, cap) {
  return !!APP_CAPS[appId] && APP_CAPS[appId].includes(cap);
}

export const DEVICE_SWITCHES = {
  microphone: { label: 'Voice input (microphone)', desc: 'Hold the mic to talk. Your browser turns speech into text and may send the audio to its speech service.' },
  camera: { label: 'Take a photo of a screen (camera)', desc: 'Lets "Take photo" open your camera for a screenshot-style picture.' },
};

const C = (category, names, sensitive = false) => names.map((name) => ({ id: slug(name), name, category, sensitive }));

export function slug(name) {
  const s = String(name ?? '')
    .normalize('NFKD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 40)
    .replace(/-+$/g, '');
  return s || 'app';
}

export const REAL_CATALOG = [
  ...C('Messaging', ['WhatsApp', 'Messages (SMS)', 'Telegram', 'Signal', 'Messenger']),
  ...C('Mail and calendar', ['Gmail', 'Outlook', 'Calendar']),
  ...C('Social', ['Instagram', 'Facebook', 'TikTok', 'X', 'Snapchat', 'YouTube']),
  ...C('Browsing and maps', ['Chrome', 'Safari', 'Google Maps', 'Uber']),
  ...C('Media and shopping', ['Spotify', 'Netflix', 'Amazon', 'Photos']),
  ...C('System', ['Phone settings', 'Camera']),
  ...C('Sensitive', ['My bank', 'PayPal', 'Wallet / Google Pay / Apple Pay', 'Authenticator', 'Password manager', 'Health'], true),
];

export const SENSITIVE_NOTE =
  'Screenshots of this app can show balances, codes or passwords. Whatever is in the picture is sent to your model provider. Crop or cover anything private first.';
