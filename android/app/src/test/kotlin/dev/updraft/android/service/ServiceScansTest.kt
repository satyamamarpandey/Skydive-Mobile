package dev.updraft.android.service

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scans of `app/src/main` and `core/src/main/.../screen` for the invariants of the read side (phase A7): it cannot act (A1, 6.6 rule 1:
 * node actions, gestures, global actions, screenshots and starting activities are phase A8's `ActionExecutor` only), it never touches the
 * clipboard (A8), it asks for no text-changed or notification events (A6), and an event is looked at by type and package only.
 */
class ServiceScansTest {
    private val appSources = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    private val coreScreen = File("../core/src/main/kotlin/dev/updraft/core/screen").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun code(f: File): String = code(f.readText())

    private fun code(text: String): String {
        val noBlock = Regex("/\\*[\\s\\S]*?\\*/").replace(text, "")
        return noBlock.lines().joinToString("\n") { it.substringBefore("//") }
    }

    private fun rel(f: File) = f.invariantSeparatorsPath.substringAfter("kotlin/")

    private val acting = listOf("performAction", "dispatchGesture", "performGlobalAction", "takeScreenshot", "startActivity", "ACTION_CLICK", "ACTION_SET_TEXT", "GestureDescription")

    private fun usesAny(text: String, words: List<String>): List<String> = code(text).let { c -> words.filter { c.contains(it) } }

    /** The files of the service: the service class and the `service` package. (`data/System.kt` opens two system screens for the person: A6.) */
    private val serviceSources = appSources.filter { rel(it).startsWith("dev/updraft/android/service/") || rel(it) == "dev/updraft/android/UpdraftAccessibilityService.kt" }

    /** Phase A8: `ActionExecutor.kt` is the one place that acts; everything else of the service is still read side (see `ActionScansTest`). `DeviceActuators.kt` (phases C3 to C5) is its device half: it makes the one `startActivity` of a hand-off and the audio and torch calls, after the gate and the token. */
    private val readSide = serviceSources.filter { rel(it) != "dev/updraft/android/service/ActionExecutor.kt" && rel(it) != "dev/updraft/android/service/DeviceActuators.kt" }

    @Test fun theReadSideNeverActs() {
        assertTrue(appSources.size > 30 && coreScreen.size >= 5 && serviceSources.size >= 6 && readSide.size == serviceSources.size - 2)
        val bad = (readSide + coreScreen).flatMap { f -> usesAny(f.readText(), acting).map { "${rel(f)}: $it" } }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun theActingScannerFindsEachConstruct() {
        for (w in acting) assertTrue(w, usesAny("node.$w(1)", acting).isNotEmpty())
        assertEquals(emptyList<String>(), usesAny("// node.performAction(1)\n/* dispatchGesture */ val a = 1", acting))
    }

    @Test fun theClipboardIsNeverTouched() {
        val words = listOf("ClipboardManager", "ClipData", "CLIPBOARD_SERVICE", "primaryClip", "ACTION_PASTE", "ACTION_COPY", "ACTION_CUT")
        val bad = (appSources + coreScreen).flatMap { f -> usesAny(f.readText(), words).map { "${rel(f)}: $it" } }
        assertEquals(emptyList<String>(), bad)
        for (w in words) assertTrue(w, usesAny("x.$w", words).isNotEmpty())
    }

    @Test fun textChangedAndNotificationTypesAppearOnlyInTheNeverMask() {
        val words = listOf("TYPE_VIEW_TEXT_CHANGED", "TYPE_VIEW_TEXT_SELECTION_CHANGED", "TYPE_NOTIFICATION_STATE_CHANGED", "TYPE_ANNOUNCEMENT", "TYPE_ALL_MASK", "TYPES_ALL_MASK")
        val bad = appSources.filter { rel(it) != "dev/updraft/android/service/ServiceCore.kt" }.flatMap { f -> usesAny(f.readText(), words).map { "${rel(f)}: $it" } }
        assertEquals(emptyList<String>(), bad)
        val core = code(File("src/main/kotlin/dev/updraft/android/service/ServiceCore.kt"))
        val masks = core.substringAfter("const val LISTENING_MASK").substringBefore("const val NEVER_MASK")
        assertTrue(words.none { masks.contains(it) })
    }

    @Test fun theServiceLooksAtTheTypeAndThePackageOfAnEventAndNothingElse() {
        val c = code(File("src/main/kotlin/dev/updraft/android/UpdraftAccessibilityService.kt"))
        val body = c.substringAfter("override fun onAccessibilityEvent").substringBefore("override fun onInterrupt")
        for (w in listOf(".text", ".source", ".contentDescription", "getRecord", "recordCount", ".className", ".beforeText", ".parcelableData", "getText", "getSource")) {
            assertTrue("event$w", !body.contains(w))
        }
        assertTrue(body.contains("event.eventType") && body.contains("event.packageName"))
    }

    @Test fun aPasswordNodeNeverGivesItsTextToTheTree() {
        val c = code(File("src/main/kotlin/dev/updraft/android/service/AndroidUiNode.kt"))
        assertTrue(c.contains("if (passwordNode) null else node.text"))
        assertTrue(c.contains("NodeLabeller.isPasswordInputType(node.inputType)"))
        assertEquals("the text of a node is read in one place", 1, Regex("""node\.text\b""").findAll(c).count())
    }

    @Test fun theReaderIsTheOnlyPlaceThatTurnsNodesIntoRowsAndItNeverTakesAFrame() {
        for (f in coreScreen) assertTrue(rel(f), !code(f).contains("Frame("))
        val reader = code(File("../core/src/main/kotlin/dev/updraft/core/screen/ScreenReader.kt"))
        assertTrue(reader.contains("Observation(snapshot().screen)"))
    }

    @Test fun noLoggingInTheReadSide() {
        val banned = listOf("android.util.Log", "Log.d(", "Log.i(", "Log.w(", "Log.e(", "println(", "printStackTrace", "System.out", "System.err")
        val bad = (appSources + coreScreen).flatMap { f -> usesAny(f.readText(), banned).map { "${rel(f)}: $it" } }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun theCoreScreenPackageHasNoAndroidImport() {
        val bad = coreScreen.filter { code(it).contains("import android.") }.map { rel(it) }
        assertEquals(emptyList<String>(), bad)
    }
}
