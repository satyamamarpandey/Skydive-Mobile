// A tiny static server for local use and the tests: `node scripts/serve.mjs [port]`.
// Service workers and installing need a secure context: http://localhost counts.
// It listens on 127.0.0.1 only, serves an allow-list of files, and sends the
// same security headers a real host should (see _headers).
import http from 'node:http';
import { readFile, stat } from 'node:fs/promises';
import { extname, isAbsolute, join, normalize, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const TYPES = {
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8', '.json': 'application/json', '.webmanifest': 'application/manifest+json',
  '.svg': 'image/svg+xml', '.png': 'image/png', '.jpg': 'image/jpeg', '.ico': 'image/x-icon', '.txt': 'text/plain; charset=utf-8',
};
// Only these are served: the app, and nothing else in the repository.
const ALLOWED_FILES = new Set(['index.html', 'manifest.webmanifest', 'sw.js']);
const ALLOWED_DIRS = ['css', 'js', 'icons'];

export const CSP =
  "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; font-src 'self'; " +
  "connect-src 'self' https: http://localhost:* http://127.0.0.1:*; manifest-src 'self'; worker-src 'self'; " +
  "form-action 'self'; base-uri 'none'; object-src 'none'; frame-ancestors 'none'";

const SECURITY_HEADERS = {
  'content-security-policy': CSP,
  'x-content-type-options': 'nosniff',
  'referrer-policy': 'no-referrer',
  'permissions-policy': 'microphone=(self), camera=(self), geolocation=(), payment=(), usb=()',
  'cache-control': 'no-cache',
};

/** Maps a request path to a file under ROOT, or null if it must not be served. */
export function resolvePath(rawPath) {
  let path;
  try { path = decodeURIComponent(rawPath); } catch { return null; }
  if (path.includes('\0') || path.includes('\\')) return null;
  if (path.endsWith('/')) path += 'index.html';
  const file = normalize(join(ROOT, path));
  const rel = relative(ROOT, file);
  if (!rel || rel.startsWith('..') || isAbsolute(rel)) return null;
  const parts = rel.split(sep);
  if (parts.some((s) => s.startsWith('.'))) return null;
  if (parts.length === 1 ? !ALLOWED_FILES.has(parts[0]) : !ALLOWED_DIRS.includes(parts[0])) return null;
  return file;
}

export function createServer() {
  return http.createServer(async (req, res) => {
    try {
      if (req.method !== 'GET' && req.method !== 'HEAD') { res.writeHead(405, SECURITY_HEADERS).end(); return; }
      const url = new URL(req.url, 'http://x');
      const file = resolvePath(url.pathname);
      if (!file) { res.writeHead(404, { ...SECURITY_HEADERS, 'content-type': 'text/plain' }).end('not found'); return; }
      const st = await stat(file).catch(() => null);
      if (!st || !st.isFile()) { res.writeHead(404, { ...SECURITY_HEADERS, 'content-type': 'text/plain' }).end('not found'); return; }
      res.writeHead(200, { ...SECURITY_HEADERS, 'content-type': TYPES[extname(file)] || 'application/octet-stream' });
      res.end(req.method === 'HEAD' ? undefined : await readFile(file));
    } catch (e) {
      res.writeHead(500, SECURITY_HEADERS).end(String(e));
    }
  });
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const port = Number(process.argv[2] || process.env.PORT || 8080);
  createServer().listen(port, '127.0.0.1', () => console.log(`Updraft on http://localhost:${port}/`));
}
