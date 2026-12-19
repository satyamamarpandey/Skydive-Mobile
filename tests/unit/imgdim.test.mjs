// Decompression-bomb guard (v1.5.1): the pixel size is read from header bytes only, and huge pictures are refused
// before any decode (guide import, and the shared limits the photo path uses).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { imageDimensions, tooLarge, blobTooLarge, MAX_SIDE, MAX_PIXELS } from '../../js/imgdim.js';
import { importGuide, reencodeImage } from '../../js/guides.js';

const be32 = (n) => [(n >>> 24) & 255, (n >>> 16) & 255, (n >>> 8) & 255, n & 255];
const ascii = (s) => [...s].map((c) => c.charCodeAt(0));
/** A tiny PNG: signature and an IHDR that claims w x h. The rest is not a real image. */
export const png = (w, h) => Uint8Array.from([0x89, ...ascii('PNG'), 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, ...ascii('IHDR'), ...be32(w), ...be32(h), 8, 2, 0, 0, 0, 0, 0, 0, 0]);
const gif = (w, h) => Uint8Array.from([...ascii('GIF89a'), w & 255, w >> 8, h & 255, h >> 8, 0, 0, 0]);
const jpeg = (w, h, { pre = 0 } = {}) => Uint8Array.from([0xFF, 0xD8, 0xFF, 0xE0, 0, 2 + pre, ...new Array(pre).fill(0), 0xFF, 0xC0, 0, 17, 8, h >> 8, h & 255, w >> 8, w & 255, 3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1]);
const riff = (...body) => Uint8Array.from([...ascii('RIFF'), 0, 0, 0, 0, ...ascii('WEBP'), ...body]);
const vp8x = (w, h) => riff(...ascii('VP8X'), 10, 0, 0, 0, 0, 0, 0, 0, (w - 1) & 255, ((w - 1) >> 8) & 255, ((w - 1) >> 16) & 255, (h - 1) & 255, ((h - 1) >> 8) & 255, ((h - 1) >> 16) & 255);
const vp8l = (w, h) => { const a = w - 1; const b = h - 1; return riff(...ascii('VP8L'), 5, 0, 0, 0, 0x2F, a & 255, ((a >> 8) & 0x3F) | ((b & 3) << 6), (b >> 2) & 255, (b >> 10) & 0x0F); };
const vp8 = (w, h) => riff(...ascii('VP8 '), 10, 0, 0, 0, 0, 0, 0, 0x9D, 0x01, 0x2A, w & 255, w >> 8, h & 255, h >> 8);

test('width and height come from the PNG, JPEG, WebP (all three kinds) and GIF headers', () => {
  assert.deepEqual(imageDimensions(png(60000, 60000)), { type: 'png', width: 60000, height: 60000 });
  assert.deepEqual(imageDimensions(png(1290, 2796)), { type: 'png', width: 1290, height: 2796 });
  assert.deepEqual(imageDimensions(gif(640, 480)), { type: 'gif', width: 640, height: 480 });
  assert.deepEqual(imageDimensions(jpeg(4000, 3000)), { type: 'jpeg', width: 4000, height: 3000 });
  assert.deepEqual(imageDimensions(jpeg(65000, 65000, { pre: 40 })), { type: 'jpeg', width: 65000, height: 65000 }, 'an APPn segment before the frame header is skipped');
  assert.deepEqual(imageDimensions(vp8x(16000, 9000)), { type: 'webp', width: 16000, height: 9000 });
  assert.deepEqual(imageDimensions(vp8l(12345, 777)), { type: 'webp', width: 12345, height: 777 });
  assert.deepEqual(imageDimensions(vp8(1024, 768)), { type: 'webp', width: 1024, height: 768 });
  assert.equal(imageDimensions(Uint8Array.from([1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12])), null, 'unknown formats are not this guard\'s business');
  assert.equal(imageDimensions(new Uint8Array(0)), null);
});

test('limits: 8192 a side, 40 megapixels; a known format with an unreadable header is refused too', () => {
  assert.equal(MAX_SIDE, 8192);
  assert.equal(MAX_PIXELS, 40_000_000);
  assert.equal(tooLarge(png(60000, 60000)), true);
  assert.equal(tooLarge(png(8193, 10)), true);
  assert.equal(tooLarge(png(10, 8193)), true);
  assert.equal(tooLarge(png(8192, 4882)), false); // 39.99 MP
  assert.equal(tooLarge(png(8192, 4883)), true); // over 40 MP
  assert.equal(tooLarge(png(7000, 7000)), true);
  assert.equal(tooLarge(png(1290, 2796)), false);
  assert.equal(tooLarge(png(0, 0)), true);
  assert.equal(tooLarge(png(60000, 60000).slice(0, 14)), true, 'truncated PNG');
  assert.equal(tooLarge(Uint8Array.from([0xFF, 0xD8, 0xFF, 0xDA, 0, 2])), true, 'JPEG with no frame header');
  assert.equal(tooLarge(jpeg(20000, 20000)), true);
  assert.equal(tooLarge(vp8x(20000, 20000)), true);
  assert.equal(tooLarge(gif(65535, 65535)), true);
  assert.equal(tooLarge(Uint8Array.from([1, 2, 3, 4])), false);
});

test('blobTooLarge reads a Blob', async () => {
  assert.equal(await blobTooLarge(new Blob([png(60000, 60000)], { type: 'image/png' })), true);
  assert.equal(await blobTooLarge(new Blob([png(100, 100)], { type: 'image/png' })), false);
});

test('guide import refuses a 60000 x 60000 PNG before any decode, with code "dimensions"', async () => {
  const b64 = Buffer.from(png(60000, 60000)).toString('base64');
  const text = JSON.stringify({ format: 'updraft-guide', v: 1, title: 'x', image: `data:image/png;base64,${b64}`, commands: [] });
  let decoded = 0;
  await assert.rejects(importGuide(text, { reencode: async () => { decoded++; return { blob: new Blob([new Uint8Array(10)], { type: 'image/jpeg' }), width: 1, height: 1 }; } }), (e) => e.code === 'dimensions');
  assert.equal(decoded, 0, 'the decoder was never called');
  // and the real decoder entry point refuses too, without touching createImageBitmap
  let bitmap = 0;
  globalThis.createImageBitmap = async () => { bitmap++; throw new Error('should not run'); };
  try {
    await assert.rejects(reencodeImage(new Blob([png(60000, 60000)], { type: 'image/png' })), (e) => e.code === 'dimensions');
  } finally { delete globalThis.createImageBitmap; }
  assert.equal(bitmap, 0);
});
