// Hand-written accessibility checks (P2-11), no dependency. checkA11y(page) returns a list of problems; the tests assert it is empty.

export async function checkA11y(page, { minContrast = 4.5, contrast = true } = {}) {
  return page.evaluate(({ minContrast, contrast }) => {
    const problems = [];
    const visible = (el) => {
      if (!el.isConnected) return false;
      for (let n = el; n; n = n.parentElement) {
        if (n.hidden || n.getAttribute('aria-hidden') === 'true') return false;
        if (n.tagName === 'DIALOG' && !n.open) return false;
        const cs = getComputedStyle(n);
        if (cs.display === 'none' || cs.visibility === 'hidden') return false;
      }
      return true;
    };
    const text = (el) => (el.textContent || '').replace(/\s+/g, ' ').trim();
    const nameOf = (el) => {
      const lb = el.getAttribute('aria-labelledby');
      if (lb) {
        const t = lb.split(/\s+/).map((id) => document.getElementById(id)).filter(Boolean).map(text).join(' ').trim();
        if (t) return t;
      }
      const al = el.getAttribute('aria-label');
      if (al && al.trim()) return al.trim();
      if (el.id) {
        const l = document.querySelector(`label[for="${CSS.escape(el.id)}"]`);
        if (l && text(l)) return text(l);
      }
      const wrap = el.closest('label');
      if (wrap) {
        const clone = wrap.cloneNode(true);
        for (const c of clone.querySelectorAll('input,select,textarea')) c.remove();
        if (text(clone)) return text(clone);
      }
      if (el.tagName === 'IMG') return el.getAttribute('alt') || '';
      const img = el.querySelector('img[alt]');
      const own = text(el) || (img && img.getAttribute('alt')) || '';
      if (own) return own;
      return el.getAttribute('title') || el.getAttribute('placeholder') || (el.dataset && el.dataset.name) || '';
    };

    // 1. every control has an accessible name
    const SEL = 'button, a[href], input:not([type=hidden]), select, textarea, [role=tab], [role=radio], [role=switch]';
    for (const el of document.querySelectorAll(SEL)) {
      if (!visible(el) && !(el.closest('label.pill-btn') && el.type === 'file')) continue;
      if (el.type === 'file' && el.hidden) continue;
      if (!nameOf(el)) problems.push(`no accessible name: <${el.tagName.toLowerCase()}${el.id ? `#${el.id}` : ''} class="${el.className}">`);
    }
    // 2. no duplicate ids
    const seen = new Map();
    for (const el of document.querySelectorAll('[id]')) seen.set(el.id, (seen.get(el.id) || 0) + 1);
    for (const [id, n] of seen) if (n > 1) problems.push(`duplicate id: ${id} x${n}`);
    // 3. open dialogs are labelled
    for (const d of document.querySelectorAll('dialog[open]')) {
      if (!nameOf(d) && !d.getAttribute('aria-labelledby') && !d.getAttribute('aria-label')) problems.push(`dialog without a label: #${d.id}`);
      const lb = d.getAttribute('aria-labelledby');
      if (lb && !text(document.getElementById(lb) || document.body.firstChild)) problems.push(`dialog label is empty: #${d.id}`);
    }
    // 4. aria id references resolve
    for (const el of document.querySelectorAll('[aria-labelledby],[aria-describedby],[aria-controls],[aria-owns]')) {
      for (const attr of ['aria-labelledby', 'aria-describedby', 'aria-controls', 'aria-owns']) {
        const v = el.getAttribute(attr);
        if (!v) continue;
        for (const id of v.split(/\s+/)) if (!document.getElementById(id)) problems.push(`${attr} -> #${id} does not exist (on ${el.tagName.toLowerCase()}#${el.id})`);
      }
    }
    // 5. images have alt
    for (const img of document.querySelectorAll('img')) if (!img.hasAttribute('alt')) problems.push(`img without alt: ${img.id || img.src.slice(0, 40)}`);

    // 6. contrast of text against its effective background
    if (contrast) {
      const parse = (c) => {
        const m = /rgba?\(([^)]+)\)/.exec(c);
        if (!m) return [0, 0, 0, 0];
        const p = m[1].split(/[ ,/]+/).filter(Boolean).map(Number);
        return [p[0], p[1], p[2], p.length > 3 ? p[3] : 1];
      };
      const over = (top, bottom) => {
        const a = top[3] + bottom[3] * (1 - top[3]);
        if (a === 0) return [0, 0, 0, 0];
        return [0, 1, 2].map((i) => (top[i] * top[3] + bottom[i] * bottom[3] * (1 - top[3])) / a).concat(a);
      };
      // The colours behind an element: its ancestors' backgrounds composited over the page colour. A gradient is judged
      // at each of its colour stops (the worst one counts).
      const backdrops = (el) => {
        const chain = [];
        for (let n = el; n; n = n.parentElement) chain.push(n);
        let acc = [[11, 16, 32, 1]];
        for (const n of chain.reverse()) {
          const cs = getComputedStyle(n);
          const stops = /gradient/.test(cs.backgroundImage) ? [...cs.backgroundImage.matchAll(/rgba?\([^)]+\)/g)].map((m) => parse(m[0])) : [];
          const solid = parse(cs.backgroundColor);
          acc = (stops.length ? stops : [solid]).flatMap((layer) => acc.map((base) => over(layer, base)));
          if (acc.length > 12) acc = acc.slice(0, 12);
        }
        return acc;
      };
      const lum = ([r, g, b]) => {
        const f = (v) => { const s = v / 255; return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4; };
        return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b);
      };
      const ratio = (a, b) => { const [x, y] = [lum(a), lum(b)].sort((p, q) => q - p); return (x + 0.05) / (y + 0.05); };
      const TEXT = ['#status-text', '.pill-btn', '.hint', '#steps li', '#steps small', '#bubble', '#blocked-text', '#confirm-text', '#confirm-reason', '#confirm-preview', '.modes button', '.surface-tabs button',
        'dialog[open] h2', 'dialog[open] p', 'dialog[open] label', 'dialog[open] li', 'dialog[open] small', 'dialog[open] .cap-label', 'dialog[open] .app-main b', '.update-notice span', '.paused span', '#answer-body p', '#answer-body li', '.chip'];
      const checked = new Set();
      for (const sel of TEXT) {
        for (const el of document.querySelectorAll(sel)) {
          if (checked.has(el) || !visible(el) || !text(el)) continue;
          checked.add(el);
          const cs = getComputedStyle(el);
          let r = Infinity;
          for (const bg of backdrops(el)) r = Math.min(r, ratio(over(parse(cs.color), bg), bg));
          if (r < minContrast) problems.push(`contrast ${r.toFixed(2)} < ${minContrast}: ${sel} "${text(el).slice(0, 30)}"`);
        }
      }
    }
    return problems;
  }, { minContrast, contrast });
}

/** The ids (or data-mode/data-surface) of the focusable controls in the dock, in DOM order. */
export function dockTabOrder(page) {
  return page.evaluate(() => {
    const out = [];
    const label = (el) => el.id || el.dataset.mode || el.dataset.surface || el.className;
    for (const el of document.querySelectorAll('.dock button:not([disabled]), .dock textarea, .dock a[href], .dock [tabindex="0"]')) {
      if (el.tabIndex < 0) continue;
      let ok = true;
      for (let n = el; n && n !== document.body; n = n.parentElement) if (n.hidden || getComputedStyle(n).display === 'none') { ok = false; break; }
      if (ok) out.push(label(el));
    }
    return out;
  });
}
