// A tiny static server for local use and the tests: `node scripts/serve.mjs [port]`.
// Service workers and installing need a secure context: http://localhost counts.
// It listens on 127.0.0.1 only, serves an allow-list of files, and sends the
// same security headers a real host should (see _headers).
import http from 'node:http';
import { readFile, stat } from 'node:fs/promises';
import { readFileSync } from 'node:fs';
import { extname, isAbsolute, join, normalize, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const TYPES = {
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8', '.json': 'application/json', '.webmanifest': 'application/manifest+json',
  '.svg': 'image/svg+xml', '.png': 'image/png', '.jpg': 'image/jpeg', '.ico': 'image/x-icon', '.txt': 'text/plain; charset=utf-8',
};
import { shipFiles } from './shiplist.mjs';
import { SECURITY_HEADERS } from './headers.mjs';

const DEFAULT_HEADERS = Object.fromEntries(Object.entries(SECURITY_HEADERS).map(([k, v]) => [k.toLowerCase(), v]));
export const CSP = SECURITY_HEADERS['Content-Security-Policy'];

/** A built tree (dist/) carries its own generated _headers, with the import-map hash in its CSP: serve exactly that. */
export function headersFor(root) {
  try {
    const text = readFileSync(join(root, '_headers'), 'utf8');
    const out = {};
    for (const line of text.split('\n')) {
      const m = /^\s+([A-Za-z-]+):\s*(.+)$/.exec(line);
      if (m) out[m[1].toLowerCase()] = m[2].trim();
    }
    if (out['content-security-policy']) return out;
  } catch { /* the source tree has no _headers in its root served set */ }
  return DEFAULT_HEADERS;
}

/** Maps a request path to a file under ROOT, or null if it must not be served. */
export function resolvePath(rawPath, root = ROOT, overrides = {}) {
  let path;
  try { path = decodeURIComponent(rawPath); } catch { return null; }
  if (path.includes('\0') || path.includes('\\')) return null;
  if (path.endsWith('/')) path += 'index.html';
  if (Object.hasOwn(overrides, path)) return overrides[path];
  const file = normalize(join(root, path));
  const rel = relative(root, file);
  if (!rel || rel.startsWith('..') || isAbsolute(rel)) return null;
  if (!shipFiles(root).includes(rel.split(sep).join('/'))) return null;
  return file;
}

export function createServer({ root = ROOT, overrides = {} } = {}) {
  const HEADERS = headersFor(root);
  return http.createServer(async (req, res) => {
    try {
      if (req.method !== 'GET' && req.method !== 'HEAD') { res.writeHead(405, HEADERS).end(); return; }
      const url = new URL(req.url, 'http://x');
      const file = resolvePath(url.pathname, root, overrides);
      if (!file) { res.writeHead(404, { ...HEADERS, 'content-type': 'text/plain' }).end('not found'); return; }
      const st = await stat(file).catch(() => null);
      if (!st || !st.isFile()) { res.writeHead(404, { ...HEADERS, 'content-type': 'text/plain' }).end('not found'); return; }
      res.writeHead(200, { ...HEADERS, 'content-type': TYPES[extname(file)] || 'application/octet-stream' });
      res.end(req.method === 'HEAD' ? undefined : await readFile(file));
    } catch (e) {
      res.writeHead(500, HEADERS).end(String(e));
    }
  });
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const port = Number(process.argv[2] || process.env.PORT || 8080);
  createServer().listen(port, '127.0.0.1', () => console.log(`Updraft on http://localhost:${port}/`));
}
