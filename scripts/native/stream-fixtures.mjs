#!/usr/bin/env node
// The fixture generator of the real-time voice layer (docs/REALTIME-VOICE-SPEC.md 11.4).
//
//   node scripts/native/stream-fixtures.mjs --write    write shared/fixtures/voice/*.json
//   node scripts/native/stream-fixtures.mjs --check    compare with what is committed; exit 1 on any difference
//
// The traces and the expected salient events (commits, tails, controls, cancels, drops ...) are written by hand in
// scripts/native/lib/stream-cases/, worked out from the rules of the spec. This script runs the JS reference (js/stream.js) on every
// trace and FAILS if the salient events differ from the hand-written expectation: a difference is either a bug in the reference or an
// arithmetic slip in the case, and is resolved against the spec, never by copying the output. What the expectation does not name
// (state, done, final, ...) is taken from the reference output and frozen, so the other platforms must reproduce it too.

import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { loadAll, readWorld, runCase, SALIENT } from './lib/stream-harness.mjs';
import { allCases } from './lib/stream-cases/index.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const OUT = path.join(ROOT, 'shared/fixtures/voice');

const ascii = (s) => s.replace(/[^\x20-\x7e\n]/g, (c) => `\\u${c.charCodeAt(0).toString(16).padStart(4, '0')}`);
const line = (v) => JSON.stringify(v);

function caseText(c, out, needs) {
  const head = { id: c.id, lang: c.lang, langs: c.langs, needs, flavor: c.flavor, config: c.config, ...(c.world ? { world: c.world } : {}), ...(c.note ? { note: c.note } : {}) };
  const keys = Object.keys(head).map((k) => `      ${line(k)}: ${line(head[k])}`).join(',\n');
  const ins = c.in.map((e) => `        ${line(e)}`).join(',\n');
  const outs = out.map((e) => `        ${line(e)}`).join(',\n');
  return `    {\n${keys},\n      "in": [\n${ins}\n      ],\n      "out": [\n${outs}\n      ]\n    }`;
}

export function fileText(name, cases) {
  const note = name === 'core' ? 'Language-neutral rules (taint, stop, order, ledger, caps), English text.' : `Cases in language "${name}". The lists behind them are a machine draft: not reviewed by a native speaker.`;
  return ascii(`{\n  "format": 1,\n  "file": ${line(name)},\n  "note": ${line(note)},\n  "cases": [\n${cases.map((x) => caseText(x.c, x.out, x.needs)).join(',\n')}\n  ]\n}\n`);
}

/** Compares the salient events of a run with the hand-written expectation; returns problem strings. */
export function checkExpect(c, out) {
  const got = out.filter((e) => SALIENT.has(e.e));
  const bad = [];
  if (!c.expect) return [`${c.id}: no hand-written expectation`];
  if (got.length !== c.expect.length) bad.push(`${c.id}: ${got.length} salient events, expected ${c.expect.length}`);
  for (let i = 0; i < Math.min(got.length, c.expect.length); i++) {
    for (const [k, v] of Object.entries(c.expect[i])) {
      if (JSON.stringify(got[i][k]) !== JSON.stringify(v)) bad.push(`${c.id}: event ${i + 1} (${got[i].e} at ${got[i].t}): ${k} is ${JSON.stringify(got[i][k])}, expected ${JSON.stringify(v)}`);
    }
  }
  if (bad.length) bad.push(`${c.id}: got ${got.map((e) => `${e.t}:${e.e}${e.id ? `#${e.id}` : ''}${e.c ? `:${e.c}` : ''}${e.why ? `:${e.why}` : ''}`).join(' ')}`);
  return bad;
}

export async function buildFixtures() {
  const lib = await loadAll();
  const world = await readWorld();
  const files = new Map();
  const problems = [];
  const ids = new Set();
  const counts = {};
  for (const [name, list] of Object.entries(await allCases())) {
    const done = [];
    for (const c of list) {
      if (ids.has(c.id)) problems.push(`duplicate case id ${c.id}`);
      ids.add(c.id);
      const { out, needs } = await runCase(c, world, lib);
      problems.push(...checkExpect(c, out));
      done.push({ c, out, needs });
    }
    counts[name] = done.length;
    files.set(`${name}.json`, fileText(name, done));
  }
  return { files, problems, counts };
}

async function main() {
  const check = process.argv.includes('--check');
  const { files, problems, counts } = await buildFixtures();
  if (problems.length) { console.error(problems.join('\n')); process.exit(2); }
  let bad = 0;
  for (const [rel, text] of files) {
    const p = path.join(OUT, rel);
    if (check) {
      const cur = existsSync(p) ? await readFile(p, 'utf8') : null;
      if (cur !== text) { console.error(`stale: shared/fixtures/voice/${rel}`); bad++; }
    } else { await mkdir(path.dirname(p), { recursive: true }); await writeFile(p, text); }
  }
  if (!check) console.log(`stream-fixtures: wrote ${files.size} files (${Object.entries(counts).map(([k, v]) => `${k} ${v}`).join(', ')})`);
  if (bad) { console.error('run: node scripts/native/stream-fixtures.mjs --write'); process.exit(1); }
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) await main();
