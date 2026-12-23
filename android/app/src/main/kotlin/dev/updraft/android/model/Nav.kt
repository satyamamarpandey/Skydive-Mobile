package dev.updraft.android.model

/** The screens of the app shell. State only; nothing here is reachable from an intent (D7). */
sealed interface Dest {
    data object Home : Dest
    data class Onboarding(val step: OnboardStep) : Dest
    data object Disclosure : Dest
    data object Settings : Dest
    data object Provider : Dest
    data object Realtime : Dest
    data class Apps(val focus: String? = null) : Dest
    data object Activity : Dest
    data object Language : Dest
    data object Diagnostics : Dest
    data object Workflows : Dest
    data object WorkflowEditor : Dest

    /** The account screens (docs/ACCOUNTS-SPEC.md 10.1). Reachable only from Settings and the wall, and only in a build with a configuration; no intent, link or voice command opens it. */
    data object Account : Dest
}

enum class OnboardStep { WELCOME, DISCLOSURE, PROVIDER, APPS, MODE, ACCOUNT }

/** A refusal the person should see, with the one thing they can do about it: open the panel. There is no "allow" here (D5, D6). */
data class BlockedInfo(val message: String, val app: String?)

/** The scan line of the panel (`role="status"`). */
sealed interface ScanState {
    data object Idle : ScanState
    data object Scanning : ScanState
    data class Done(val message: String) : ScanState
}
