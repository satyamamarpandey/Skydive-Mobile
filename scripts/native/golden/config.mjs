// What the golden recorder wraps (docs/NATIVE-APPS-SPEC.md 2.5). Module name = file name without extension.
// Only functions that take and return plain data are listed. Asynchronous functions, functions that need
// storage, the DOM or a clock object, and the ones that make random ids are left out on purpose (see EXCLUDED).

export const MODULES = {
  commands: {
    file: 'js/commands.js',
    functions: ['parseLine', 'parseAll', 'cleanLine', 'quote', 'takeQuoted', 'normalizeKey', 'targetPoint'],
    classes: { LineParser: { methods: ['feed', 'flush'], state: ['prose', 'errors', 'count'] } },
  },
  textnorm: {
    file: 'js/textnorm.js',
    functions: ['displayText', 'fold', 'skeleton', 'collapseSpaced', 'squeezeCjk', 'matchForms', 'mixedScript', 'showBidi'],
  },
  safety: {
    file: 'js/safety.js',
    functions: ['classify', 'isRisky', 'gate', 'describeParts', 'describe'],
  },
  permissions: {
    file: 'js/permissions.js',
    functions: [
      'defaultPermissions', 'normalizePermissions', 'appEnabled', 'can', 'canGuide', 'canSpeak', 'maySpeak', 'enabledPracticeIds',
      'allowAll', 'reconcile', 'setApp', 'setCap', 'applyRecommended', 'addRealApp', 'removeRealApp', 'setRealApp', 'setRealCap',
      'setDevice', 'setAllowUnlisted', 'revokeAll', 'viewScreen', 'accessSummary',
    ],
  },
  apps: {
    file: 'js/apps.js',
    functions: ['appName', 'resolveApp', 'appOffers', 'slug'],
  },
  instant: {
    file: 'js/instant.js',
    functions: ['asciiDigits', 'grammarOrder'],
    classes: { InstantMatcher: { methods: ['match', 'matchEarly'], state: ['lastScroll'] } },
  },
  prompt: {
    file: 'js/prompt.js',
    functions: ['languageRule', 'systemPrompt', 'formatElements', 'turnMessage', 'omitElementTable'],
  },
  audit: {
    file: 'js/audit.js',
    functions: ['auditDescribe'],
  },
  routines: {
    file: 'js/routines.js',
    functions: ['cleanText', 'cleanRoutine'],
  },
  voice: {
    file: 'js/voice.js',
    functions: ['validSpeechLang', 'speechTag', 'pickVoice', 'chunkText'],
  },
  providers: {
    file: 'js/providers.js',
    functions: ['redact', 'safeHost', 'providerHost', 'isLocalUrl', 'egress', 'speedHints', 'providerLabel'],
  },
  i18n: {
    file: 'js/i18n.js',
    functions: ['pickLocale', 'validateCatalog', 'isRtl'],
  },
  markdown: {
    file: 'js/markdown.js',
    functions: ['parseMarkdown'],
  },
};

/** The existing suites that are run under the recorder, in `tests/unit/<name>.test.mjs`. */
export const SUITES = [
  'commands', 'safety', 'safety-permissions', 'permissions', 'apps', 'risk-words', 'textnorm', 'instant-grammar',
  'instant-prompt-store', 'injection', 'p1-adversarial', 'audit', 'p3-routines', 'voice', 'providers', 'i18n', 'markdown',
];

/** Modules of the data export (docs/NATIVE-APPS-SPEC.md 1.1) and extra sources whose hash goes in the manifest. */
export const EXTRA_SOURCES = [
  'js/risk-words.js', 'js/confusables.js', 'js/locale-en.js', 'tests/fixtures/hostile-strings.mjs',
];

/** Minimum corpus sizes (cases = lines) that native-fresh.test.mjs enforces (docs/NATIVE-APPS-SPEC.md 2.5). */
export const MINIMUMS = {
  commands: 2300, textnorm: 2500, safety: 1500, permissions: 250, instant: 1200, prompt: 300,
  rest: 400, // every other module together
};

/** Listed so that nobody wonders: functions left unrecorded and why. */
export const EXCLUDED = {
  'routines.newId': 'random ids',
  'routines.sanitizeRoutines': 'random ids when an id is missing',
  'routines.addRoutine': 'random ids',
  'audit.record/list/clear': 'need storage',
  'providers.stream/readSSE': 'asynchronous; replayed from the MockWebServer side in A5',
  'i18n.t/tParts': 'depend on the loaded catalog (state); covered by the catalogs in shared/data/locales',
  'instant.loadGrammars': 'asynchronous; the grammars are data in shared/data/instant-grammar',
};
