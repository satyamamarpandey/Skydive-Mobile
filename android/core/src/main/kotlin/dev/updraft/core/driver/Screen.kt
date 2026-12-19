package dev.updraft.core.driver

import dev.updraft.core.commands.Element

enum class ScreenKind(val id: String) {
    PHONE("phone"), PHOTO("photo"),
    ;

    companion object {
        fun of(id: String?): ScreenKind? = entries.firstOrNull { it.id == id }
    }
}

/**
 * One screen as the planner sees it (`snapshot()` of ARCHITECTURE.md 2.1). A driver returns the raw one; the model only ever
 * gets [dev.updraft.core.policy.ModelView] of it. [appId] is the package (or declared app key) in front, `home` for the
 * launcher, empty when it is not known. [app] is its label. Element rows are the table of the spec: `id`, `role`, `name`,
 * `x y w h`, and the optional flags the gate reads (`app`, `risk`, `opens`, `sens`, `secure`, `idName`, `preview`, ...).
 */
data class Screen(
    val kind: ScreenKind = ScreenKind.PHONE,
    val width: Double = 360.0,
    val height: Double = 640.0,
    val app: String = "",
    val appId: String = "",
    val elements: List<Element> = emptyList(),
    /** Set by the model view when the app in front is not permitted: no row is shown. */
    val blocked: Boolean = false,
    /** Set by the model view when reading is not permitted for the app in front. */
    val redacted: Boolean = false,
    /**
     * A credential screen (spec 6.2): a password field is on screen or the window is known secure. Every name and value is hidden,
     * no frame may be taken and `type` is refused. Set by the driver, never by the model view.
     */
    val credential: Boolean = false,
    /** The reader hit its node, row, character or time budget (spec 4.2): the table is not the whole screen. */
    val truncated: Boolean = false,
)
