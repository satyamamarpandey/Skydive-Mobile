package dev.updraft.core

/** Platform-free facts about the core. The logic ported from `js/` arrives in phases A2 to A4. */
object CoreInfo {
    /** Schema of the native settings blob (`native 1`, docs/NATIVE-APPS-SPEC.md 7.4). */
    const val SETTINGS_SCHEMA: Int = 1

    /** The PWA version whose behaviour the golden files in `shared/golden` were recorded from. */
    const val PWA_BASELINE: String = "1.5.1"
}
