package dev.updraft.core.policy

/** An app id: a practice-app id, a package name on Android, a declared app key on iPhone. `home` is the launcher. */
typealias AppId = String

/** The launcher, as the gate and the permission model name it. */
const val HOME: AppId = "home"

/** What a spoken or written app name resolves to. */
sealed interface AppRef {
    /** The launcher ("home", "home screen"). */
    data object Home : AppRef

    data class App(val id: AppId) : AppRef
}

/**
 * What the gate asks about apps (docs/NATIVE-APPS-SPEC.md 2.4). In the PWA these are six practice apps; on a phone they are
 * installed apps. The gate algorithm does not change.
 */
interface AppRegistry {
    /** By label or alias. Null: there is no such app. [AppRef.Home]: the launcher. */
    fun resolveApp(name: String): AppRef?

    /** PracticeRegistry: `APP_CAPS`. Device registries: always true. */
    fun offers(app: AppId, cap: Cap): Boolean

    fun label(app: AppId): String

    fun category(app: AppId): AppCategory
}
