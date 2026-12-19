// The companion and the drawing overlay (Freefall's on-screen companion and
// draw.py, for a touch screen). Everything is in screen coordinates of the
// surface below it (the practice phone, or a shared screenshot): an SVG with
// a matching viewBox scales with it.

const NS = 'http://www.w3.org/2000/svg';
export const STATES = ['idle', 'listening', 'thinking', 'working', 'paused', 'error', 'done'];
const FADE_MS = 6000;
let overlays = 0;

function svg(tag, attrs = {}) {
  const el = document.createElementNS(NS, tag);
  for (const [k, v] of Object.entries(attrs)) el.setAttribute(k, v);
  return el;
}

export class Overlay {
  constructor(host) {
    this.host = host;
    host.classList.add('overlay');
    this.svg = svg('svg', { class: 'ink', preserveAspectRatio: 'none' });
    const defs = svg('defs');
    this.markerId = `arrowhead-${++overlays}`; // one marker per overlay: ids must be unique in the page
    const marker = svg('marker', { id: this.markerId, viewBox: '0 0 10 10', refX: '8', refY: '5', markerWidth: '6', markerHeight: '6', orient: 'auto-start-reverse' });
    marker.appendChild(svg('path', { d: 'M0,0 L10,5 L0,10 z', fill: 'currentColor' }));
    defs.appendChild(marker);
    this.svg.appendChild(defs);
    this.layer = svg('g');
    this.svg.appendChild(this.layer);
    host.appendChild(this.svg);

    this.companion = document.createElement('div');
    this.companion.className = 'companion idle';
    for (const c of ['c-ring', 'c-core', 'c-label']) {
      const part = document.createElement('span');
      part.className = c;
      this.companion.appendChild(part);
    }
    host.appendChild(this.companion);
    this.setSize(360, 720);
    this.moveTo(300, 640, '', 0);
  }

  /**
   * Magnifier (P2-11). { mode: 'lens', source: () => <img|video> }: a 140 px round 2x lens beside the pointer, drawn
   * from the image. { mode: 'ring' }: on the practice phone (DOM, not an image) the companion's ring is enlarged. null: off.
   */
  setMagnifier(cfg) {
    this.mag = cfg || null;
    this.host.classList.toggle('mag-ring', !!cfg && cfg.mode === 'ring');
    if (!cfg || cfg.mode !== 'lens') this._hideLens();
  }

  _hideLens() {
    if (this.lens) this.lens.hidden = true;
  }

  _drawLens(x, y) {
    const cfg = this.mag;
    if (!cfg || cfg.mode !== 'lens' || typeof cfg.source !== 'function') return;
    const src = cfg.source();
    const nw = src && (src.naturalWidth || src.videoWidth);
    const nh = src && (src.naturalHeight || src.videoHeight);
    if (!src || !nw || !nh) { this._hideLens(); return; }
    if (!this.lens) {
      this.lens = document.createElement('canvas');
      this.lens.className = 'lens';
      this.lens.width = 280;
      this.lens.height = 280;
      this.lens.setAttribute('aria-hidden', 'true');
      this.host.appendChild(this.lens);
    }
    const hw = this.host.clientWidth || this.w;
    const k = this.w / hw; // image pixels per CSS pixel
    const half = 35 * k; // a 70 px window shown at 140 px: 2x
    const ctx = this.lens.getContext('2d');
    ctx.clearRect(0, 0, 280, 280);
    try {
      ctx.drawImage(src, ((x - half) / this.w) * nw, ((y - half) / this.h) * nh, ((2 * half) / this.w) * nw, ((2 * half) / this.h) * nh, 0, 0, 280, 280);
    } catch { this._hideLens(); return; }
    const px = (x / this.w) * hw;
    const py = (y / this.h) * (this.host.clientHeight || this.h);
    const left = px > hw - 180 ? px - 170 : px + 30; // beside the pointer, away from the edge
    this.lens.style.left = `${Math.max(0, left)}px`;
    this.lens.style.top = `${Math.max(0, py - 70)}px`;
    this.lens.hidden = false;
  }

  setSize(w, h) {
    this.w = w;
    this.h = h;
    this.svg.setAttribute('viewBox', `0 0 ${w} ${h}`);
    this.clear();
  }

  setState(state, label) {
    for (const s of STATES) this.companion.classList.toggle(s, s === state);
    if (label != null) this.setLabel(label);
    this.state = state;
  }

  setLabel(text) {
    const l = this.companion.querySelector('.c-label');
    l.textContent = text && this.localize ? this.localize(text) : text || '';
    l.hidden = !text;
  }

  /** Flies the companion to a screen point. Resolves when it lands. */
  moveTo(x, y, label, ms = 380) {
    const px = Math.max(0, Math.min(this.w, x));
    const py = Math.max(0, Math.min(this.h, y));
    this.companion.style.transitionDuration = `${ms}ms`;
    this.companion.style.left = `${(px / this.w) * 100}%`;
    this.companion.style.top = `${(py / this.h) * 100}%`;
    this.companion.classList.toggle('flip', px > this.w * 0.6);
    if (label != null) this.setLabel(label);
    this.pos = { x: px, y: py };
    this._drawLens?.(px, py);
    return ms > 0 ? new Promise((r) => setTimeout(r, ms)) : Promise.resolve();
  }

  pulse() {
    const p = document.createElement('span');
    p.className = 'tap-pulse';
    p.style.left = this.companion.style.left;
    p.style.top = this.companion.style.top;
    this.host.appendChild(p);
    setTimeout(() => p.remove(), 600);
  }

  clear() {
    this._hideLens();
    this.layer.replaceChildren();
  }

  _add(node, keep) {
    node.classList.add('drawn');
    this.layer.appendChild(node);
    if (!keep) setTimeout(() => node.classList.add('fade'), FADE_MS);
    if (!keep) setTimeout(() => node.remove(), FADE_MS + 700);
    return node;
  }

  _labelAt(x, y, text, g) {
    if (!text) return;
    const t = svg('text', { x, y, class: 'ink-label', 'text-anchor': 'middle' });
    t.textContent = text;
    const bgW = Math.min(this.w - 4, text.length * 7.2 + 14);
    const bx = Math.max(2, Math.min(this.w - bgW - 2, x - bgW / 2));
    const bg = svg('rect', { x: bx, y: y - 13, width: bgW, height: 19, rx: 9.5, class: 'ink-label-bg' });
    t.setAttribute('x', bx + bgW / 2);
    g.appendChild(bg);
    g.appendChild(t);
  }

  /** Draws one show command. Returns the point the companion should visit. */
  draw(cmd) {
    const a = cmd.args || {};
    const el = a.element;
    const g = svg('g', { class: `shape ${cmd.verb}` });
    let at = null;
    switch (cmd.verb) {
      case 'box': {
        const r = el ? { x: el.x - 3, y: el.y - 3, w: el.w + 6, h: el.h + 6 } : { x: a.x, y: a.y, w: a.w, h: a.h };
        g.appendChild(svg('rect', { x: r.x, y: r.y, width: r.w, height: r.h, rx: 8, class: 'ink-stroke' }));
        this._labelAt(r.x + r.w / 2, r.y > 24 ? r.y - 8 : r.y + r.h + 18, a.label, g);
        at = { x: r.x + r.w, y: r.y + r.h };
        break;
      }
      case 'circle': {
        const c = el ? { x: el.x + el.w / 2, y: el.y + el.h / 2, r: Math.max(el.w, el.h) / 2 + 6 } : { x: a.x, y: a.y, r: a.r };
        g.appendChild(svg('circle', { cx: c.x, cy: c.y, r: c.r, class: 'ink-stroke' }));
        this._labelAt(c.x, c.y - c.r - 8 > 12 ? c.y - c.r - 8 : c.y + c.r + 18, a.label, g);
        at = { x: c.x + c.r * 0.7, y: c.y + c.r * 0.7 };
        break;
      }
      case 'arrow': {
        let x1 = a.x;
        let y1 = a.y;
        let x2 = a.x2;
        let y2 = a.y2;
        if (el) {
          x2 = el.x + el.w / 2;
          y2 = el.y;
          x1 = Math.max(10, Math.min(this.w - 10, x2 - 60));
          y1 = Math.max(10, y2 - 70);
          if (y2 < 80) { y2 = el.y + el.h; y1 = Math.min(this.h - 10, y2 + 70); }
        }
        const mx = (x1 + x2) / 2 - (y2 - y1) * 0.2;
        const my = (y1 + y2) / 2 + (x2 - x1) * 0.2;
        g.appendChild(svg('path', { d: `M${x1},${y1} Q${mx},${my} ${x2},${y2}`, class: 'ink-stroke', 'marker-end': `url(#${this.markerId})` }));
        this._labelAt(x1, y1 > 24 ? y1 - 8 : y1 + 18, a.label, g);
        at = { x: x2, y: y2 };
        break;
      }
      case 'step': {
        const p = el ? { x: el.x + el.w - 6, y: el.y + 6 } : { x: a.x, y: a.y };
        if (el) g.appendChild(svg('rect', { x: el.x - 3, y: el.y - 3, width: el.w + 6, height: el.h + 6, rx: 8, class: 'ink-stroke soft' }));
        g.appendChild(svg('circle', { cx: p.x, cy: p.y, r: 12, class: 'ink-badge' }));
        const t = svg('text', { x: p.x, y: p.y + 4.5, class: 'ink-badge-text', 'text-anchor': 'middle' });
        t.textContent = String(a.k);
        g.appendChild(t);
        this._labelAt(p.x, p.y > 40 ? p.y - 20 : p.y + 32, a.label, g);
        at = p;
        break;
      }
      case 'label': {
        const p = el ? { x: el.x + el.w / 2, y: el.y - 6 } : { x: a.x, y: a.y };
        this._labelAt(p.x, p.y, a.label, g);
        at = p;
        break;
      }
      case 'point': case 'move': {
        at = el ? { x: el.x + el.w / 2, y: el.y + el.h / 2 } : { x: a.x, y: a.y };
        if (cmd.verb === 'point') g.appendChild(svg('circle', { cx: at.x, cy: at.y, r: 18, class: 'ink-stroke soft' }));
        break;
      }
      case 'clear':
        this.clear();
        return null;
      default:
        return null;
    }
    this._add(g, a.keep);
    return at;
  }
}
