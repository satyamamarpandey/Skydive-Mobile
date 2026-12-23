// All fixture cases by file: core, then one list per language (docs/REALTIME-VOICE-SPEC.md 11.1).
import en from './en.mjs';

export async function allCases() {
  const files = { en };
  try { files.core = (await import('./core.mjs')).default; } catch (e) { if (e.code !== 'ERR_MODULE_NOT_FOUND') throw e; }
  try { Object.assign(files, (await import('./langs.mjs')).default); } catch (e) { if (e.code !== 'ERR_MODULE_NOT_FOUND') throw e; }
  return files;
}
