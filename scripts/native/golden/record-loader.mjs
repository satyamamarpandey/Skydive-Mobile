// Module customisation hooks (node:module register). When a file under tests/ imports one of the recorded
// modules, resolve() answers with a generated shim that re-exports the real module with every listed function
// wrapped by the recorder. Imports between js/ modules are not redirected, so only test-level calls are recorded.

import { pathToFileURL, fileURLToPath } from 'node:url';
import path from 'node:path';

let config;
export async function initialize(data) {
  config = data;
}

const SHIM = '#golden-shim';

export async function resolve(specifier, context, nextResolve) {
  const r = await nextResolve(specifier, context);
  const parent = context.parentURL || '';
  if (!parent.startsWith(config.testsUrl) || parent.includes(SHIM)) return r;
  if (!r.url.startsWith('file:')) return r;
  const rel = path.relative(config.root, fileURLToPath(r.url)).split(path.sep).join('/');
  if (!config.modules[rel]) return r;
  return { ...r, url: `${r.url}${SHIM}`, shortCircuit: true };
}

export async function load(url, context, nextLoad) {
  if (!url.endsWith(SHIM)) return nextLoad(url, context);
  const realUrl = url.slice(0, -SHIM.length);
  const rel = path.relative(config.root, fileURLToPath(realUrl)).split(path.sep).join('/');
  const spec = config.modules[rel];
  const real = await import(realUrl);
  const lines = [
    `import * as real from ${JSON.stringify(realUrl)};`,
    `import { wrapFn, wrapClass } from ${JSON.stringify(config.recorderUrl)};`,
  ];
  for (const name of Object.keys(real)) {
    if (name === 'default') { lines.push('export default real.default;'); continue; }
    if (spec.functions.includes(name) && typeof real[name] === 'function') {
      lines.push(`export const ${name} = wrapFn(${JSON.stringify(spec.name)}, ${JSON.stringify(name)}, real.${name});`);
    } else if (spec.classes?.[name]) {
      lines.push(`export const ${name} = wrapClass(${JSON.stringify(spec.name)}, ${JSON.stringify(name)}, real.${name}, ${JSON.stringify(spec.classes[name])});`);
    } else {
      lines.push(`export const ${name} = real.${name};`);
    }
  }
  return { format: 'module', shortCircuit: true, source: lines.join('\n') };
}

export { pathToFileURL };
