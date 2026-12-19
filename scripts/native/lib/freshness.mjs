// The freshness rules of shared/golden/manifest.json (docs/NATIVE-APPS-SPEC.md 1.1, 2.5), as pure functions
// so that tests/unit/native-fresh.test.mjs can also test the checker itself.

/** Sources whose hash differs from the manifest, that the manifest does not list, or that no longer exist. */
export function staleSources(listed, current) {
  const changed = [];
  const missing = [];
  for (const [rel, sha] of Object.entries(listed)) {
    if (!(rel in current)) missing.push(rel);
    else if (current[rel] !== sha) changed.push(rel);
  }
  const unlisted = Object.keys(current).filter((rel) => !(rel in listed));
  return { changed, missing, unlisted, ok: !changed.length && !missing.length && !unlisted.length };
}

/** The corpus sizes of docs/NATIVE-APPS-SPEC.md 2.5. `rest` is every module that has no minimum of its own. */
export function shortfalls(manifest) {
  const out = [];
  const { minimums, modules } = manifest;
  for (const [name, min] of Object.entries(minimums)) {
    if (name === 'rest') continue;
    const n = modules[name]?.cases ?? 0;
    if (n < min) out.push(`${name}: ${n} < ${min}`);
  }
  const rest = Object.entries(modules).filter(([m]) => !(m in minimums)).reduce((n, [, v]) => n + v.cases, 0);
  if (rest < minimums.rest) out.push(`rest: ${rest} < ${minimums.rest}`);
  return out;
}
