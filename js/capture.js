// Desktop screen capture (P3-2, I16). One press of "Capture a window" asks the browser for a window or screen,
// takes ONE frame, and stops every track at once: nothing is recorded and nothing stays open. The frame becomes the
// screenshot; the person still has to say which app it is from before a task can run.

export const MAX_SIDE = 1600;
let busy = false; // one picker at a time: a second press while it is open starts nothing

/**
 * One frame as a JPEG Blob. The stream's tracks are stopped as soon as the frame is on the canvas (or on any failure).
 * `allowed()` is the device permission, read again after the browser's picker answers and while waiting for the first
 * frame: a grant that arrives after the permission went off (the switch, "Revoke all") takes no frame.
 * Throws Error('cancelled') when the person dismissed the browser's picker, the permission went off or a capture is
 * already under way; Error('capture') on any other failure.
 */
export async function captureFrame({ mediaDevices = globalThis.navigator?.mediaDevices, doc = globalThis.document, maxSide = MAX_SIDE, timeoutMs = 4000, allowed = () => true } = {}) {
  if (busy || !allowed()) throw new Error('cancelled');
  busy = true;
  let stream = null;
  const stop = () => { for (const t of stream?.getTracks() || []) { try { t.stop(); } catch { /* already ended */ } } };
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
  try {
    try {
      stream = await mediaDevices.getDisplayMedia({ video: true, audio: false });
    } catch (e) {
      throw new Error(e?.name === 'NotAllowedError' || e?.name === 'AbortError' ? 'cancelled' : 'capture');
    }
    if (!allowed()) throw new Error('cancelled'); // turned off while the picker was open
    const video = doc.createElement('video');
    video.muted = true;
    video.playsInline = true;
    video.srcObject = stream;
    // play() may never settle (a minimised window sends no frame): it must not keep the stream open.
    await Promise.race([Promise.resolve().then(() => video.play?.()).catch(() => {}), sleep(timeoutMs)]);
    const t0 = Date.now();
    while ((!video.videoWidth || video.readyState < 2) && Date.now() - t0 < timeoutMs) {
      if (!allowed()) throw new Error('cancelled');
      await sleep(30);
    }
    if (!allowed()) throw new Error('cancelled');
    const w0 = video.videoWidth;
    const h0 = video.videoHeight;
    if (!w0 || !h0 || video.readyState < 2) throw new Error('capture');
    const s = Math.min(1, maxSide / Math.max(w0, h0));
    const c = doc.createElement('canvas');
    c.width = Math.max(1, Math.round(w0 * s));
    c.height = Math.max(1, Math.round(h0 * s));
    c.getContext('2d').drawImage(video, 0, 0, c.width, c.height);
    stop(); // before anything else: the frame is taken
    video.srcObject = null;
    const blob = await new Promise((res) => c.toBlob(res, 'image/jpeg', 0.9));
    if (!blob) throw new Error('capture');
    return blob;
  } catch (e) {
    throw e?.message === 'cancelled' ? e : new Error('capture');
  } finally {
    stop();
    busy = false;
  }
}
