// Copy mode: `node scripts/build.mjs [outDir]`. Empties dist/, copies the app
// verbatim and writes dist/_headers. No dependency. (--bundle arrives in P2.)
import { rm, mkdir, copyFile, writeFile } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { shipFiles } from './shiplist.mjs';
import { renderHeadersFile } from './headers.mjs';
import { writeSwManifest } from './integrity.mjs';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));

export async function build({ root = ROOT, out = join(root, 'dist') } = {}) {
  await rm(out, { recursive: true, force: true });
  await mkdir(out, { recursive: true });
  const files = shipFiles(root);
  for (const f of files) {
    await mkdir(dirname(join(out, f)), { recursive: true });
    await copyFile(join(root, f), join(out, f));
  }
  // The manifest in sw.js is computed from the files as they are in `out`, so it matches what is deployed.
  writeSwManifest(out);
  await writeFile(join(out, '_headers'), renderHeadersFile());
  return files;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const arg = process.argv[2];
  const files = await build(arg ? { out: resolve(arg) } : {});
  console.log(`dist/: ${files.length} files + _headers`);
}
