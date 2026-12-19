// The only place that turns a string into DOM (P1-2). With Trusted Types
// enforced (CSP `require-trusted-types-for 'script'`), a plain string assigned
// to innerHTML throws everywhere else. The one policy is created here, once,
// and is never exported. The string is parsed into an inert <template>,
// stripped of everything the practice phone does not emit, and only then
// attached.

// The exact set of tags js/sandbox.js emits.
export const ALLOWED_TAGS = new Set(['b', 'br', 'button', 'div', 'h2', 'input', 'p', 'small', 'span', 'textarea']);
const BLOCKED_ATTRS = new Set(['style', 'srcdoc', 'href', 'src', 'action', 'formaction']);

// The one script URL the page may hand to the browser: its own service worker (registration is a sink too).
const SW_URL = 'sw.js';

let policy = null;
function getPolicy() {
  if (policy === null) {
    policy = false;
    try {
      if (globalThis.trustedTypes?.createPolicy) {
        policy = globalThis.trustedTypes.createPolicy('updraft-phone', {
          createHTML: (x) => x,
          createScriptURL: (x) => {
            if (x !== SW_URL) throw new TypeError('Only the service worker script may be loaded.');
            return x;
          },
        });
      }
    } catch { /* a duplicate or a missing allowance: fall back to the string */ }
  }
  return policy;
}
const html = (s) => (getPolicy() ? getPolicy().createHTML(s) : s);

/** The service worker address as a TrustedScriptURL (a plain string where Trusted Types do not exist). */
export function serviceWorkerUrl() {
  return getPolicy() ? getPolicy().createScriptURL(SW_URL) : SW_URL;
}

/** Replaces the children of `root` with `markup`, keeping only allowed tags and attributes. */
export function renderSafe(root, markup) {
  const tpl = document.createElement('template');
  tpl.innerHTML = html(String(markup));
  const walk = (node) => {
    for (const el of [...node.children]) {
      if (!ALLOWED_TAGS.has(el.localName)) { el.remove(); continue; }
      for (const attr of [...el.attributes]) {
        const n = attr.name.toLowerCase();
        if (n.startsWith('on') || BLOCKED_ATTRS.has(n)) el.removeAttribute(attr.name);
      }
      walk(el);
    }
  };
  walk(tpl.content);
  root.replaceChildren(tpl.content);
}
