package dev.updraft.core.act

import dev.updraft.core.driver.Frame
import java.util.concurrent.ConcurrentHashMap

/** What the OS said to a request for a screenshot. [SecureWindow] is `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW`: the window is `FLAG_SECURE`. */
sealed interface ShotResult {
    class Ok(val frame: Frame) : ShotResult

    /** The OS refused because the window is secure. Always final for that window: nothing retries it and nothing is sent. */
    data object SecureWindow : ShotResult

    data class Failed(val code: Int) : ShotResult
}

/** Takes a screenshot of one window (phase A12 implements it with `takeScreenshotOfWindow`). Until then [None] says no. */
fun interface ScreenshotSource {
    suspend fun capture(windowId: Int): ShotResult

    companion object {
        val None = ScreenshotSource { ShotResult.Failed(NOT_AVAILABLE) }

        /** `AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW` (API 34). A test in the app module pins this against the SDK constant. */
        const val ERROR_SECURE_WINDOW = 6
        const val NOT_AVAILABLE = -1

        /** The mapping an Android implementation applies to the error code of a failed screenshot: a secure window is never a plain failure. */
        fun failure(code: Int): ShotResult = if (code == ERROR_SECURE_WINDOW) ShotResult.SecureWindow else ShotResult.Failed(code)
    }
}

/**
 * The windows the OS has said are secure. `AccessibilityWindowInfo` does not expose `FLAG_SECURE`, so a window is learned to be secure when
 * a screenshot of it fails with `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW`. From then on the reader treats it as a credential screen (via the
 * `secureProbe` of `AndroidUiWindows`) and no frame is attempted again. A mark ends [ttlMs] after the window was last asked about (every read of
 * the screen in front asks), or when the window is gone: a secure window that stays in front stays secure however long that is.
 */
class SecureWindows(private val clock: () -> Long = System::currentTimeMillis, private val ttlMs: Long = 10 * 60_000L) {
    private val marks = ConcurrentHashMap<Int, Long>()

    fun mark(windowId: Int) { marks[windowId] = clock() }

    fun isSecure(windowId: Int): Boolean {
        val at = marks[windowId] ?: return false
        val now = clock()
        if (now - at > ttlMs) { marks.remove(windowId); return false }
        marks[windowId] = now
        return true
    }

    /** Forget windows that are not on the display any more. */
    fun retain(liveIds: Set<Int>) { marks.keys.removeAll { it !in liveIds } }

    val size: Int get() = marks.size
}
