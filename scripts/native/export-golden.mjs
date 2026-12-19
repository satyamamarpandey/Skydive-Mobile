#!/usr/bin/env node
// Records the golden parity corpus (docs/NATIVE-APPS-SPEC.md 2.5).
//
//   node scripts/native/export-golden.mjs            run the suites under the recorder, add the synthesised corpora, write shared/golden
//   node scripts/native/export-golden.mjs --check    do the same in memory and fail if shared/golden differs (slow: about a minute)
//
// The recorder is a node:module resolve/load hook (golden/register.mjs). Each existing unit suite runs in its own
// process with the hook; calls made from the test files to the listed functions are written out. golden/extra.mjs adds
// the corpora the suites were not written to be. The result is sorted and de-duplicated by case hash, so two runs write
// identical bytes. A function in the manifest with no entry in a port's registry fails that port's build.

import { spawn } from 'node:child_process';
import { readFile, writeFile, mkdir, mkdtemp, rm } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { MODULES, SUITES, MINIMUMS, EXCLUDED } from './golden/config.mjs';
import { extraCases } from './golden/extra.mjs';
import { sha256 } from './golden/canon.mjs';
import { sourceList, hashSources } from './lib/sources.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const OUT = path.join(ROOT, 'shared/golden');
const FORMAT = 1;

function runSuite(name, outFile) {
  return new Promise((resolve, reject) => {
    const child = spawn(process.execPath, ['--import', path.join(ROOT, 'scripts/native/golden/register.mjs'), path.join(ROOT, 'tests/unit', `${name}.test.mjs`)], {
      cwd: ROOT,
      env: { ...process.env, UPDRAFT_GOLDEN_OUT: outFile, NODE_OPTIONS: '' },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    let tail = '';
    const keep = (d) => { tail = (tail + d).slice(-3000); };
    child.stdout.on('data', keep);
    child.stderr.on('data', keep);
    child.on('error', reject);
    child.on('close', (code) => (code === 0 ? resolve() : reject(new Error(`suite ${name} failed (exit ${code}) under the recorder:\n${tail}`))));
  });
}

async function pool(items, size, fn) {
  const results = [];
  let i = 0;
  await Promise.all(Array.from({ length: size }, async () => {
    while (i < items.length) { const k = i++; results[k] = await fn(items[k]); }
  }));
  return results;
}

const ORDER = ['m', 'f', 'k', 'a', 'calls', 'r', 'x', 'state', 'now', 'h'];
const serialise = (line) => JSON.stringify(Object.fromEntries(ORDER.filter((k) => k in line).map((k) => [k, line[k]])));

export async function buildGolden() {
  const tmp = await mkdtemp(path.join(tmpdir(), 'updraft-golden-'));
  const skipped = {};
  const byHash = new Map();
  const conflicts = new Set();
  const counts = { recorded: 0, synthesised: 0, duplicates: 0 };
  const origin = new Map();
  const MAX_LINE = 12_000; // a whole locale catalog is not a useful case
  const add = (line, src) => {
    if (serialise(line).length > MAX_LINE) { skipped.oversize = (skipped.oversize || 0) + 1; return; }
    const body = JSON.stringify(line.calls ?? line.r ?? line.x ?? null);
    const have = byHash.get(line.h);
    if (have) {
      if (JSON.stringify(have.calls ?? have.r ?? have.x ?? null) !== body) conflicts.add(line.h);
      else counts.duplicates++;
      return;
    }
    const { src: _s, ...clean } = line;
    byHash.set(line.h, clean);
    origin.set(line.h, src);
  };
  try {
    const files = await pool(SUITES, 4, async (name) => {
      const f = path.join(tmp, `${name}.json`);
      await runSuite(name, f);
      return JSON.parse(await readFile(f, 'utf8'));
    });
    for (const r of files) {
      for (const [k, v] of Object.entries(r.skipped)) skipped[k] = (skipped[k] || 0) + v;
      for (const line of r.lines) add(line, 'recorded');
    }
    const extra = await extraCases();
    for (const [k, v] of Object.entries(extra.skipped)) skipped[`extra:${k}`] = (skipped[`extra:${k}`] || 0) + v;
    for (const line of extra.cases) add(line, 'synthesised');
  } finally {
    await rm(tmp, { recursive: true, force: true });
  }
  for (const h of conflicts) { byHash.delete(h); skipped.conflict = (skipped.conflict || 0) + 1; }

  const files = new Map();
  const modules = {};
  for (const m of Object.keys(MODULES)) modules[m] = { file: `${m}.jsonl`, cases: 0, recorded: 0, synthesised: 0, functions: {} };
  const lines = [...byHash.values()].sort((a, b) => (a.m < b.m ? -1 : a.m > b.m ? 1 : a.f < b.f ? -1 : a.f > b.f ? 1 : a.h < b.h ? -1 : 1));
  const perModule = {};
  for (const line of lines) {
    (perModule[line.m] ||= []).push(serialise(line));
    const mod = modules[line.m];
    mod.cases++;
    mod[origin.get(line.h)]++;
    counts[origin.get(line.h)]++;
    mod.functions[line.f] = (mod.functions[line.f] || 0) + 1;
  }
  for (const [m, list] of Object.entries(perModule)) {
    const text = `${list.join('\n')}\n`;
    files.set(`${m}.jsonl`, text);
    modules[m].sha256 = sha256(text);
    modules[m].functions = Object.fromEntries(Object.keys(modules[m].functions).sort().map((k) => [k, modules[m].functions[k]]));
  }
  for (const m of Object.keys(modules)) if (!modules[m].cases) throw new Error(`no cases recorded for module ${m}`);

  const sources = await hashSources(ROOT, await sourceList(ROOT));
  const pkg = JSON.parse(await readFile(path.join(ROOT, 'package.json'), 'utf8'));
  const restCases = Object.entries(modules).filter(([m]) => !(m in MINIMUMS)).reduce((n, [, v]) => n + v.cases, 0);
  const manifest = {
    format: FORMAT,
    pwaVersion: pkg.version,
    note: 'Generated by scripts/native/export-golden.mjs. Do not edit. Minimums are enforced by tests/unit/native-fresh.test.mjs.',
    totals: { cases: lines.length, ...counts, skipped: Object.fromEntries(Object.keys(skipped).sort().map((k) => [k, skipped[k]])) },
    minimums: MINIMUMS,
    restCases,
    modules,
    excluded: EXCLUDED,
    sources,
  };
  files.set('manifest.json', `${JSON.stringify(manifest, null, 2)}\n`);
  return { files, manifest };
}

const DIVERGENCES = `# Golden divergences

Intentional differences between the JavaScript implementation and a native port, by case hash (the \`h\` field of a line in
the \`.jsonl\` files), with the reason. A case listed here is skipped by that port's replay and nowhere else.

This file MUST stay empty (no rows) for \`commands\`, \`textnorm\`, \`safety\`, \`permissions\` and \`instant\`
(docs/NATIVE-APPS-SPEC.md 2.5). A mismatch in those modules is a build failure, not a divergence to accept.

| Case hash | Module | Port | Reason |
|---|---|---|---|

(none)
`;

async function main() {
  const check = process.argv.includes('--check');
  const { files, manifest } = await buildGolden();
  if (check) {
    let bad = 0;
    for (const [rel, text] of files) {
      const p = path.join(OUT, rel);
      if (!existsSync(p) || (await readFile(p, 'utf8')) !== text) { console.error(`stale: shared/golden/${rel}`); bad++; }
    }
    if (bad) { console.error('run: node scripts/native/export-golden.mjs'); process.exit(1); }
    console.log('export-golden --check: shared/golden is current');
    return;
  }
  await mkdir(OUT, { recursive: true });
  for (const [rel, text] of files) await writeFile(path.join(OUT, rel), text);
  const div = path.join(OUT, 'DIVERGENCES.md');
  if (!existsSync(div)) await writeFile(div, DIVERGENCES);
  console.log(`export-golden: ${manifest.totals.cases} cases in ${files.size - 1} files (recorded ${manifest.totals.recorded}, synthesised ${manifest.totals.synthesised}, duplicates ${manifest.totals.duplicates})`);
  for (const [m, v] of Object.entries(manifest.modules)) console.log(`  ${m.padEnd(12)} ${String(v.cases).padStart(6)}  (recorded ${v.recorded}, synthesised ${v.synthesised})`);
  console.log('  skipped:', JSON.stringify(manifest.totals.skipped));
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) await main();
