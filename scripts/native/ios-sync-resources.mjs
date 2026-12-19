// Copies the shared data that the Swift package GuideCore reads at run time from shared/data into
// ios/Packages/GuideCore/Sources/GuideCore/Resources (docs/NATIVE-APPS-SPEC.md N3: data is never copied by hand).
//
//   node scripts/native/ios-sync-resources.mjs           write the copies
//   node scripts/native/ios-sync-resources.mjs --check   exit 1 when a copy differs or is missing (offline, fast)
//
// The golden files are NOT copied: the XCTests read them from shared/golden through their own source path.

import { readFile, writeFile, mkdir, readdir, rm } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const SRC = path.join(ROOT, 'shared/data');
const DST = path.join(ROOT, 'ios/Packages/GuideCore/Sources/GuideCore/Resources');

// What the package needs: Unicode class tables, confusables (for the I10 text functions that share them), the two
// prompts, and the 14 locale catalogs.
export const FILES = ['unicode-sets.json', 'confusables.json', 'prompts.json'];

export async function plan() {
  const out = new Map();
  for (const f of FILES) out.set(f, await readFile(path.join(SRC, f)));
  for (const f of (await readdir(path.join(SRC, 'locales'))).filter((n) => n.endsWith('.json')).sort()) {
    out.set(`locales/${f}`, await readFile(path.join(SRC, 'locales', f)));
  }
  return out;
}

export async function check() {
  const want = await plan();
  const problems = [];
  for (const [rel, bytes] of want) {
    let have = null;
    try { have = await readFile(path.join(DST, rel)); } catch { /* missing */ }
    if (!have) problems.push(`missing: ${rel}`);
    else if (!have.equals(bytes)) problems.push(`differs: ${rel}`);
  }
  let extra = [];
  try {
    extra = [...(await readdir(DST)).filter((n) => n.endsWith('.json')), ...(await readdir(path.join(DST, 'locales'))).map((n) => `locales/${n}`)]
      .filter((n) => !want.has(n));
  } catch { /* nothing there yet */ }
  for (const e of extra) problems.push(`not generated: ${e}`);
  return problems;
}

async function main() {
  if (process.argv.includes('--check')) {
    const problems = await check();
    if (problems.length) {
      console.error(`ios resources are stale. Run: node scripts/native/ios-sync-resources.mjs\n${problems.join('\n')}`);
      process.exit(1);
    }
    console.log('ios resources are current');
    return;
  }
  await rm(DST, { recursive: true, force: true });
  for (const [rel, bytes] of await plan()) {
    await mkdir(path.dirname(path.join(DST, rel)), { recursive: true });
    await writeFile(path.join(DST, rel), bytes);
  }
  console.log(`wrote ${(await plan()).size} files to ${path.relative(ROOT, DST)}`);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) await main();
