// Desktop screen capture (P3-2, I16). One press of "Capture a window" asks the browser for a window or screen,
// takes ONE frame, and stops every track at once: nothing is recorded and nothing stays open. The frame becomes the
// screenshot; the person still has to say which app it is from before a task can run.

export const MAX_SIDE = 1600;
/**
 * One frame as a JPEG Blob. The stream's tracks are stopped as soon as the frame is on the canvas (or on any failure).
 * Throws Error('cancelled') when the person dismissed the browser's picker, Error('capture') on any other failure.
 */
export async function captureFrame({ mediaDevices = globalThis.navigator?.mediaDevices, doc = globalThis.document, maxSide = MAX_SIDE, timeoutMs = 4000 } = {}) {
  let stream;
  try {
    stream = await mediaDevices.getDisplayMedia({ video: true, audio: false });
  } catch (e) {
    throw new Error(e?.name === 'NotAllowedError' || e?.name === 'AbortError' ? 'cancelled' : 'capture');
  }
  const stop = () => { for (const t of stream.getTracks()) { try { t.stop(); } catch { /* already ended */ } } };
  try {
    const video = doc.createElement('video');
    video.muted = true;
    video.playsInline = true;
    video.srcObject = stream;
    await video.play?.();
    const t0 = Date.now();
    while ((!video.videoWidth || video.readyState < 2) && Date.now() - t0 < timeoutMs) await new Promise((r) => setTimeout(r, 30));
    const w0 = video.videoWidth;
    const h0 = video.videoHeight;
    if (!w0 || !h0) throw new Error('capture');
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
  }
}
