// Decompression-bomb guard: the pixel size of a PNG, JPEG, WebP or GIF, read from its header bytes alone, so an
// image that claims to be 60000 x 60000 is refused before anything tries to decode it. Pure, no DOM, no dependency.

export const MAX_SIDE = 8192;
export const MAX_PIXELS = 40_000_000;

const eq = (b, at, s) => { for (let i = 0; i < s.length; i++) if (b[at + i] !== s.charCodeAt(i)) return false; return true; };
const u16le = (b, i) => b[i] | (b[i + 1] << 8);
const u24le = (b, i) => b[i] | (b[i + 1] << 8) | (b[i + 2] << 16);
const u32be = (b, i) => ((b[i] << 24) | (b[i + 1] << 16) | (b[i + 2] << 8) | b[i + 3]) >>> 0;

function jpeg(b) {
  let i = 2;
  while (i + 3 < b.length) {
    if (b[i] !== 0xFF) return null;
    while (b[i] === 0xFF && i + 1 < b.length) i++; // fill bytes
    const m = b[i++];
    if (m === 0xD8 || m === 0x01 || (m >= 0xD0 && m <= 0xD7)) continue; // no length
    if (m === 0xD9 || m === 0xDA) return null; // end or scan data before any frame header
    if (i + 1 >= b.length) return null;
    const len = (b[i] << 8) | b[i + 1];
    if (len < 2) return null;
    if (m >= 0xC0 && m <= 0xCF && m !== 0xC4 && m !== 0xC8 && m !== 0xCC) {
      if (i + 6 >= b.length) return null;
      return { width: (b[i + 5] << 8) | b[i + 6], height: (b[i + 3] << 8) | b[i + 4] };
    }
    i += len;
  }
  return null;
}

function webp(b) {
  if (eq(b, 12, 'VP8X') && b.length >= 30) return { width: 1 + u24le(b, 24), height: 1 + u24le(b, 27) };
  if (eq(b, 12, 'VP8L') && b.length >= 25 && b[20] === 0x2F) {
    return { width: 1 + (b[21] | ((b[22] & 0x3F) << 8)), height: 1 + ((b[22] >> 6) | (b[23] << 2) | ((b[24] & 0x0F) << 10)) };
  }
  if (eq(b, 12, 'VP8 ') && b.length >= 30 && b[23] === 0x9D && b[24] === 0x01 && b[25] === 0x2A) return { width: u16le(b, 26) & 0x3FFF, height: u16le(b, 28) & 0x3FFF };
  return null;
}

/**
 * { type, width, height } from the first bytes of a file, or null when the format is not one of the four.
 * A recognised format whose header cannot be read gives width and height of 0 (callers must refuse that).
 */
export function imageDimensions(bytes) {
  const b = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let type = null;
  let d = null;
  if (b.length >= 8 && b[0] === 0x89 && eq(b, 1, 'PNG') && b[4] === 0x0D && b[5] === 0x0A && b[6] === 0x1A && b[7] === 0x0A) {
    type = 'png';
    if (b.length >= 24 && eq(b, 12, 'IHDR')) d = { width: u32be(b, 16), height: u32be(b, 20) };
  } else if (b.length >= 3 && b[0] === 0xFF && b[1] === 0xD8 && b[2] === 0xFF) {
    type = 'jpeg';
    d = jpeg(b);
  } else if (b.length >= 12 && eq(b, 0, 'RIFF') && eq(b, 8, 'WEBP')) {
    type = 'webp';
    d = webp(b);
  } else if (b.length >= 6 && (eq(b, 0, 'GIF87a') || eq(b, 0, 'GIF89a'))) {
    type = 'gif';
    if (b.length >= 10) d = { width: u16le(b, 6), height: u16le(b, 8) };
  }
  if (!type) return null;
  return { type, width: d?.width ?? 0, height: d?.height ?? 0 };
}

/** True when the picture must be refused: over the limits, or a known format whose size cannot be read. Unknown formats pass (the browser decides). */
export function tooLarge(bytes, { maxSide = MAX_SIDE, maxPixels = MAX_PIXELS } = {}) {
  const d = imageDimensions(bytes);
  if (!d) return false;
  if (!(d.width > 0 && d.height > 0)) return true;
  return d.width > maxSide || d.height > maxSide || d.width * d.height > maxPixels;
}

/** tooLarge() over a Blob or File. */
export async function blobTooLarge(blob, limits) {
  return tooLarge(new Uint8Array(await blob.arrayBuffer()), limits);
}
