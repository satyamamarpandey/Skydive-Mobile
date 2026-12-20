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

/** A screenshot at full quality for the person's own command (a PNG), or why there is none. Never given to a model. */
sealed interface FullShotResult {
    class Png(val bytes: ByteArray) : FullShotResult
    data object SecureWindow : FullShotResult
    data class Failed(val code: Int) : FullShotResult
}

/** What a frame for the model is (docs/NATIVE-APPS-SPEC.md 4.12): at most 1,024 px on the long side, JPEG quality 70, in memory only, at most one request a second. */
object FrameSpec {
    const val MAX_SIDE = 1024
    const val JPEG_QUALITY = 70

    /** The OS allows about one screenshot a second; a request inside that gap gets no frame. */
    const val MIN_GAP_MS = 1_000L

    /** The size a [w] by [h] screenshot is scaled to: the long side becomes [MAX_SIDE] (never larger than the original), the ratio is kept. */
    fun scaledSize(w: Int, h: Int): Pair<Int, Int> {
        if (w <= 0 || h <= 0) return 1 to 1
        val long = Math.max(w, h)
        if (long <= MAX_SIDE) return w to h
        val f = MAX_SIDE.toDouble() / long
        return Math.max(1, Math.round(w * f).toInt()) to Math.max(1, Math.round(h * f).toInt())
    }

    fun dataUrl(jpeg: ByteArray): String = "data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(jpeg)
}

/** The one-a-second budget of the OS. A refusal by policy never uses it; an attempt does, whatever the OS answers. */
class ShotLimiter(private val clock: () -> Long = System::currentTimeMillis, private val gapMs: Long = FrameSpec.MIN_GAP_MS) {
    private var last = Long.MIN_VALUE

    @Synchronized
    fun tryTake(): Boolean {
        val now = clock()
        if (last != Long.MIN_VALUE && now - last in 0 until gapMs) return false
        last = now
        return true
    }
}

/** Takes a screenshot of one window (`takeScreenshotOfWindow` on API 34 and later, else the display). Until the app supplies one, [None] says no. */
fun interface ScreenshotSource {
    suspend fun capture(windowId: Int): ShotResult

    /** The same, at full quality, for the person's own screenshot command. */
    suspend fun captureFull(windowId: Int): FullShotResult = FullShotResult.Failed(NOT_AVAILABLE)

    companion object {
        val None = ScreenshotSource { ShotResult.Failed(NOT_AVAILABLE) }

        /** `AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW` (API 34). A test in the app module pins this against the SDK constant. */
        const val ERROR_SECURE_WINDOW = 6
        const val NOT_AVAILABLE = -1

        /** The mapping an Android implementation applies to the error code of a failed screenshot: a secure window is never a plain failure. */
        fun failure(code: Int): ShotResult = if (code == ERROR_SECURE_WINDOW) ShotResult.SecureWindow else ShotResult.Failed(code)

        fun fullFailure(code: Int): FullShotResult = if (code == ERROR_SECURE_WINDOW) FullShotResult.SecureWindow else FullShotResult.Failed(code)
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

/** Why the person's own screenshot was not taken. */
enum class ShotRefusal { LOCKED, NO_WINDOW, PROTECTED, CREDENTIAL, SECURE, SENSITIVE, TOO_SOON, FAILED }

sealed interface UserShot {
    class Taken(val png: ByteArray) : UserShot
    data class Refused(val why: ShotRefusal) : UserShot
}
