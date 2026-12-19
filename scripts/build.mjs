// Release build: `node scripts/build.mjs [outDir] [--bundle | --bundle=auto]`. No dependency.
//
//   copy mode   Empties dist/, copies the app verbatim.
//   bundle mode (P2-14) Bundles js/app.js into dist/js/app.js plus split chunks and minifies the CSS with esbuild,
//               fetched with npx at build time (never a dependency of the app).
//   both        (P2-13) inject an import map with a SHA-256 for every script into dist/index.html, put the hash of that
//               inline script in the dist CSP (meta and _headers), regenerate the service worker's manifest and write
//               release.json. A tampered script then fails to load.
//
// Exit codes: 0 ok, 1 build failure, 3 `--bundle` could not get esbuild. `--bundle=auto` falls back to copy mode (exit 0).
import { rm, mkdir, copyFile, writeFile, readFile, readdir } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { shipFiles } from './shiplist.mjs';
import { renderHeadersFile, cspFor } from './headers.mjs';
import { writeSwManifest } from './integrity.mjs';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
export const ESBUILD = 'esbuild@0.28.2';

const sri = (buf) => `sha256-${createHash('sha256').update(buf).digest('base64')}`;
const NPX = process.platform === 'win32' ? 'npx.cmd' : 'npx';

/** Runs esbuild through npx. Returns { ok, reason? }. `check` only asks for its version. */
export function runEsbuild(args, { cwd = ROOT } = {}) {
  try {
    execFileSync(NPX, ['--yes', ESBUILD, ...args], { cwd, stdio: 'pipe', timeout: 180_000 });
    return { ok: true };
  } catch (e) {
    return { ok: false, reason: String(e.stderr || e.message || e).trim().split('\n').slice(-3).join(' ') };
  }
}

const gitCommit = (root) => {
  try { return execFileSync('git', ['rev-parse', 'HEAD'], { cwd: root, stdio: 'pipe' }).toString().trim(); } catch { return 'unknown'; }
};

async function listFiles(dir, rel = '') {
  const out = [];
  for (const e of await readdir(join(dir, rel), { withFileTypes: true })) {
    const p = rel ? `${rel}/${e.name}` : e.name;
    if (e.isDirectory()) out.push(...(await listFiles(dir, p)));
    else out.push(p);
  }
  return out.sort();
}

/** The chunks app.js loads statically (import … from "./c-….js"), followed through the chunks themselves. */
export function staticChunks(jsDir, files) {
  const read = async (f) => readFile(join(jsDir, f), 'utf8');
  return (async () => {
    const seen = new Set();
    const walk = async (f) => {
      for (const m of (await read(f)).matchAll(/\b(?:from|import)\s*["']\.\/(c-[\w-]+\.js)["']/g)) {
        if (files.includes(m[1]) && !seen.has(m[1])) { seen.add(m[1]); await walk(m[1]); }
      }
    };
    await walk('app.js');
    return [...seen].sort();
  })();
}

/**
 * build({ root, out, bundle }): bundle is false, true ('--bundle') or 'auto'.
 * Returns { files, bundled, release } or, when --bundle could not run, { unavailable: reason }.
 */
export async function build({ root = ROOT, out = join(root, 'dist'), bundle = false, commit } = {}) {
  let bundled = false;
  if (bundle) {
    const probe = runEsbuild(['--version'], { cwd: root });
    if (!probe.ok) {
      if (bundle === true) return { unavailable: probe.reason };
      console.warn(`esbuild unavailable: ${probe.reason}. Building without the bundle.`);
    } else bundled = true;
  }

  await rm(out, { recursive: true, force: true });
  await mkdir(out, { recursive: true });
  const src = shipFiles(root);
  for (const f of src) {
    if (bundled && (f.startsWith('js/') || f === 'css/app.css')) continue;
    await mkdir(dirname(join(out, f)), { recursive: true });
    await copyFile(join(root, f), join(out, f));
  }

  if (bundled) {
    const js = runEsbuild(['js/app.js', '--bundle', '--format=esm', '--splitting', '--minify', '--target=es2022', `--outdir=${join(out, 'js')}`, '--entry-names=[name]', '--chunk-names=c-[hash]', '--log-level=warning'], { cwd: root });
    if (!js.ok) throw new Error(`esbuild failed: ${js.reason}`);
    const css = runEsbuild(['css/app.css', '--minify', `--outfile=${join(out, 'css/app.css')}`, '--log-level=warning'], { cwd: root });
    if (!css.ok) throw new Error(`esbuild failed: ${css.reason}`);
  }

  // ---- dist/index.html: preload links, then the import map ----
  const jsFiles = (await listFiles(join(out, 'js'))).filter((f) => f.endsWith('.js'));
  let html = await readFile(join(out, 'index.html'), 'utf8');
  if (bundled) {
    const chunks = await staticChunks(join(out, 'js'), jsFiles);
    html = html.replace(/ {2}<link rel="modulepreload" href="[^"]+">\n/g, '');
    const links = chunks.map((c) => `  <link rel="modulepreload" href="js/${c}">\n`).join('');
    html = html.replace('  <script type="module" src="js/app.js"></script>', `${links}  <script type="module" src="js/app.js"></script>`);
  }
  const integrity = {};
  for (const f of jsFiles) integrity[`./js/${f}`] = sri(await readFile(join(out, 'js', f)));
  const importMap = JSON.stringify({ integrity });
  const scriptHash = sri(Buffer.from(importMap));
  const csp = cspFor({ meta: true, scriptHashes: [scriptHash] });
  html = html.replace(/<meta http-equiv="Content-Security-Policy" content="[^"]*">/, `<meta http-equiv="Content-Security-Policy" content="${csp}">`);
  // The import map must come before every module script and preload.
  html = html.replace('  <meta name="referrer" content="no-referrer">', `  <meta name="referrer" content="no-referrer">\n  <script type="importmap">${importMap}</script>`);
  if (!html.includes('<script type="importmap">')) throw new Error('index.html has no place for the import map');
  await writeFile(join(out, 'index.html'), html);

  // The manifest in sw.js is computed from the files as they are in `out`, so it matches what is deployed.
  writeSwManifest(out);
  const headersFile = renderHeadersFile({ scriptHashes: [scriptHash] });
  await writeFile(join(out, '_headers'), headersFile);

  // ---- release.json: no timestamp, so the same commit builds the same bytes ----
  const files = {};
  for (const f of [...shipFiles(out), '_headers']) files[f] = sri(await readFile(join(out, f)));
  const sorted = Object.fromEntries(Object.entries(files).sort(([a], [b]) => (a < b ? -1 : 1)));
  const pkg = JSON.parse(await readFile(join(root, 'package.json'), 'utf8'));
  const release = {
    version: pkg.version,
    commit: commit ?? gitCommit(root),
    bundle: bundled,
    files: sorted,
    digest: createHash('sha256').update(JSON.stringify(sorted)).digest('hex'),
  };
  await writeFile(join(out, 'release.json'), `${JSON.stringify(release, null, 2)}\n`);
  return { files: shipFiles(root), bundled, release, scriptHash };
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const args = process.argv.slice(2);
  const flag = args.find((a) => a.startsWith('--bundle'));
  const bundle = flag === '--bundle' ? true : flag === '--bundle=auto' ? 'auto' : false;
  const arg = args.find((a) => !a.startsWith('--'));
  try {
    const r = await build({ ...(arg ? { out: resolve(arg) } : {}), bundle });
    if (r.unavailable) {
      console.error(`esbuild unavailable: ${r.unavailable}`);
      process.exit(3);
    }
    console.log(`dist/: ${Object.keys(r.release.files).length} files, ${r.bundled ? 'bundled' : 'copied'}, digest ${r.release.digest.slice(0, 12)}`);
  } catch (e) {
    console.error(e.message);
    process.exit(1);
  }
}
