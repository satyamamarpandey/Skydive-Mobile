// Live camera "point and ask" (P2-9, I16). A surface with the same contract as a screenshot: the agent
// reads one frozen picture, can only point and draw, and never acts. A frame is captured only when the
// user submits a task on this surface; nothing is recorded or stored; the camera stops on its own.

export const IDLE_MS = 2 * 60 * 1000;

export function createCameraSurface({
  video, still, mediaDevices = globalThis.navigator?.mediaDevices, policy, maxSide = 1024,
  doc = globalThis.document, setTimeoutImpl = globalThis.setTimeout, clearTimeoutImpl = globalThis.clearTimeout, onChange = () => {}, onIdle = () => {},
} = {}) {
  let stream = null;
  let idleTimer = null;
  let starting = null; // the pending start(), if any
  let epoch = 0; // stop() moves it on, so a getUserMedia answer that arrives after a stop is thrown away
  const s = {
    dataUrl: null,
    width: 0,
    height: 0,
    frozen: false,

    get live() { return !!stream && stream.getTracks().some((t) => t.readyState === 'live'); },

    /**
     * Opens the camera (video only, never audio). Must be called from a user click; needs the Live camera permission.
     * The browser's own prompt can stay open for a long time. If stop() ran meanwhile (tab change, hidden page, Stop,
     * permission revoked), or the permission is no longer on, the stream that arrives late is stopped at once and
     * never shown (I16). A second start() while one is pending joins it: one click, one stream.
     */
    start() {
      const allowed = () => {
        const p = typeof policy === 'function' ? policy() : policy;
        return !!p && !!p.device && p.device.liveCamera === true;
      };
      if (!allowed()) return Promise.reject(new Error('camera-off'));
      if (!mediaDevices?.getUserMedia) return Promise.reject(new Error('camera-unsupported'));
      if (stream) return Promise.resolve();
      if (starting) return starting;
      const mine = ++epoch;
      const p = (async () => {
        const got = await mediaDevices.getUserMedia({ video: { facingMode: { ideal: 'environment' }, width: { ideal: 1280 } }, audio: false });
        if (mine !== epoch || !allowed()) {
          for (const t of got.getTracks()) t.stop();
          throw new Error('camera-off');
        }
        stream = got;
        video.srcObject = stream;
        try { await video.play?.(); } catch { /* autoplay can be refused; the frame still renders */ }
        if (stream !== got) return; // stopped while the video was starting
        s.frozen = false;
        s.touch();
        onChange(s);
      })();
      starting = p;
      const clear = () => { if (starting === p) starting = null; };
      p.then(clear, clear);
      return p;
    },

    /** Keeps the camera on while the person is using it. */
    touch() {
      clearTimeoutImpl(idleTimer);
      idleTimer = stream ? setTimeoutImpl(() => { s.stop(); onIdle(); }, IDLE_MS) : null;
    },

    /** Freezes the current frame (long side <= maxSide, JPEG 0.8). Called only when the user submits a task here. */
    freeze() {
      if (!stream) throw new Error('camera-off');
      const vw = video.videoWidth || 0;
      const vh = video.videoHeight || 0;
      if (!vw || !vh) throw new Error('camera-not-ready');
      const k = Math.min(1, maxSide / Math.max(vw, vh));
      const w = Math.max(1, Math.round(vw * k));
      const h = Math.max(1, Math.round(vh * k));
      const c = doc.createElement('canvas');
      c.width = w;
      c.height = h;
      c.getContext('2d').drawImage(video, 0, 0, w, h);
      s.dataUrl = c.toDataURL('image/jpeg', 0.8);
      s.width = w;
      s.height = h;
      still.src = s.dataUrl;
      still.hidden = false;
      video.pause?.();
      s.frozen = true;
      s.touch();
      onChange(s);
      return { width: w, height: h };
    },

    /** Back to the live view. */
    unfreeze() {
      still.hidden = true;
      still.removeAttribute?.('src');
      s.dataUrl = null;
      s.frozen = false;
      if (stream) video.play?.().catch?.(() => {});
      s.touch();
      onChange(s);
    },

    /** Stops every track and forgets the picture. */
    stop() {
      epoch++;
      starting = null;
      clearTimeoutImpl(idleTimer);
      idleTimer = null;
      if (stream) for (const t of stream.getTracks()) t.stop();
      stream = null;
      try { video.srcObject = null; } catch { /* ignore */ }
      s.dataUrl = null;
      s.frozen = false;
      still.hidden = true;
      still.removeAttribute?.('src');
      onChange(s);
    },

    // ---- the Surface contract (same as a screenshot) ----
    snapshot() { return { kind: 'photo', width: s.width, height: s.height }; },
    currentApp() { return '@camera'; },
    image() { return { dataUrl: s.dataUrl }; },
    resolve() { return null; },
    execute() { return { ok: false, text: 'a camera picture cannot be tapped' }; },
    elementAt() { return null; },
    focused() { return null; },
  };
  return s;
}
