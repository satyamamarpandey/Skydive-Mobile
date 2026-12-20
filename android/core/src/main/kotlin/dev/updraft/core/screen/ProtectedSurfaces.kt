package dev.updraft.core.screen

import dev.updraft.core.policy.DeviceWorld
import java.util.Locale

/** Why a window is a protected surface (docs/NATIVE-APPS-SPEC.md 6.2, invariant A3). */
enum class ProtectedReason { OWN, PACKAGE, OVERLAY, SYSTEM_PROMPT }

/**
 * Protected surfaces: Updraft's own windows, the packages of `shared/data/sensitive-packages.json`'s `protected` list (permission
 * controller, package installers, VPN dialogs, credential manager), any window of type system or accessibility overlay that an enabled
 * app does not own, and the system prompts that live in a package that is otherwise only sensitive (the keyguard, biometric and
 * credential prompts, the screen-capture consent, the device-admin screen). A protected window is never in a table and never a target.
 *
 * The system prompts are told by the ids of their views. The list is a best knowledge of AOSP and is checked on devices (A16
 * checklist): a missing marker is covered by the package list and by the fact that SystemUI is sensitive and off by default.
 */
object ProtectedSurfaces {
    /** Packages whose windows may hold a system prompt. */
    private val SYSTEM_PACKAGES = setOf("com.android.systemui", "android", "com.android.settings", "com.google.android.gms")

    /** Lower-case parts of a view id that mark a system prompt. */
    private val PROMPT_MARKERS = listOf(
        "keyguard", "bouncer", "lockscreen", "lock_screen", "biometric", "auth_credential", "fingerprint", "face_unlock",
        "media_projection", "mediaprojection", "screen_capture", "screencapture", "screen_share", "screenshare", "projection", "device_admin", "deviceadmin", "admin_warning",
    )

    private const val SCAN_NODES = 80
    private const val SCAN_DEPTH = 5

    fun reason(window: UiWindow, root: UiNode?, world: DeviceWorld): ProtectedReason? {
        val pkg = window.pkg
        if (pkg != null) {
            if (pkg == world.registry.ownPackage) return ProtectedReason.OWN
            if (world.isProtected(pkg)) return ProtectedReason.PACKAGE
        }
        if ((window.type == WindowType.ACCESSIBILITY_OVERLAY || window.type == WindowType.SYSTEM) && (pkg == null || !world.permitted(pkg))) {
            return ProtectedReason.OVERLAY
        }
        if (pkg != null && pkg in SYSTEM_PACKAGES && root != null && hasPromptMarker(root)) return ProtectedReason.SYSTEM_PROMPT
        return null
    }

    /** The same decision for the package alone (a node action is aimed at a package, not at a window). */
    fun packageProtected(pkg: String?, world: DeviceWorld): Boolean = pkg != null && world.isProtected(pkg)

    /** Breadth first over the top of the tree: a prompt names itself near the root. Bounded, so a hostile tree costs nothing. */
    fun hasPromptMarker(root: UiNode): Boolean {
        var seen = 0
        var level = listOf(root)
        var depth = 0
        while (level.isNotEmpty() && depth <= SCAN_DEPTH) {
            val next = ArrayList<UiNode>()
            for (n in level) {
                if (++seen > SCAN_NODES) return false
                val id = n.viewId?.lowercase(Locale.ROOT)
                if (id != null && PROMPT_MARKERS.any { id.contains(it) }) return true
                next.addAll(n.children)
            }
            level = next
            depth++
        }
        return false
    }
}
