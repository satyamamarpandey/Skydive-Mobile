// `node --import scripts/native/golden/register.mjs tests/unit/<suite>.test.mjs` runs a suite with the recorder.
import { register } from 'node:module';
import { pathToFileURL, fileURLToPath } from 'node:url';
import path from 'node:path';
import { MODULES } from './config.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../..');
const modules = {};
for (const [name, spec] of Object.entries(MODULES)) modules[spec.file] = { name, ...spec };

register('./record-loader.mjs', {
  parentURL: import.meta.url,
  data: {
    root,
    testsUrl: pathToFileURL(path.join(root, 'tests') + path.sep).href,
    recorderUrl: pathToFileURL(path.join(root, 'scripts/native/golden/recorder.mjs')).href,
    modules,
  },
});
