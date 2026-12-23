package dev.updraft.android.service

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Invariant A1 and docs/NATIVE-APPS-SPEC.md 6.6 rule 1 on the app side: every call that acts on the phone is in `ActionExecutor.kt`, nothing
 * of it is reachable from anything but the core's hands, the model-planned drive exists only in `src/full`, and the clipboard and the
 * dangerous global actions are not there. (The core side is `ActScansTest` of `:core`.)
 */
class ActionScansTest {
    private val roots = listOf("src/main/kotlin", "src/full/kotlin", "src/play/kotlin")
    private val sources = roots.flatMap { r -> File(r).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }

    private fun code(text: String): String {
        val noBlock = Regex("/\\*[\\s\\S]*?\\*/").replace(text, "")
        return noBlock.lines().joinToString("\n") { it.substringBefore("//") }
    }

    private fun rel(f: File) = f.invariantSeparatorsPath.substringAfter("kotlin/")

    private fun files(vararg words: String, from: List<File> = sources): Set<String> =
        from.filter { f -> val c = code(f.readText()); words.any { c.contains(it) } }.map { it.name }.toSet()

    private val acting = arrayOf(
        "performAction(", "dispatchGesture(", "performGlobalAction(", "takeScreenshot", "startActivity(", "GestureDescription", "commitText(", "sendKeyEvent(",
        "performEditorAction(", "ACTION_CLICK", "ACTION_SET_TEXT", "ACTION_LONG_CLICK",
    )

    @Test fun everyCallThatActsOnThePhoneIsInTheActionExecutorFile() {
        assertTrue(sources.size > 35)
        // `data/System.kt` opens two system screens (accessibility settings, app info) for the person who tapped a button in Updraft's own UI (A6).
        // `overlay/PanelOpener.kt` starts Updraft's own screen on a touch of the person on the Blocked card (A9).
        // `capture/ShareSheet.kt` starts the system share sheet for the one capture the person made, on their touch of Share (A12).
        // `service/DeviceActuators.kt` starts the one fixed intent of a hand-off or a clock action, after the gate and the token (phase C4, I10a).
        val forThePerson = sources.filter { rel(it) in setOf("dev/updraft/android/data/System.kt", "dev/updraft/android/overlay/PanelOpener.kt", "dev/updraft/android/capture/ShareSheet.kt") }
        assertEquals(3, forThePerson.size)
        assertEquals(setOf("ActionExecutor.kt"), files(*acting.filter { it != "startActivity(" }.toTypedArray()))
        assertEquals(setOf("ActionExecutor.kt", "DeviceActuators.kt"), files("startActivity(", from = sources - forThePerson.toSet()))
    }

    @Test fun theNodeActuatorIsCalledOnlyByTheNodeWrapper() {
        assertEquals(setOf("AndroidUiNode.kt", "ActionExecutor.kt"), files("NodeActuator"))
        val node = code(File("src/main/kotlin/dev/updraft/android/service/AndroidUiNode.kt").readText())
        assertEquals(1, Regex("""NodeActuator\.perform\(""").findAll(node).count())
    }

    @Test fun theActuatorsAreBuiltOnlyWhereTheServiceIsWired() {
        // The Android actuators are made in the one file that names every OS seam of the service (OsSeams.kt); the host gets them only through that seam.
        assertEquals(setOf("OsSeams.kt", "ActionExecutor.kt"), files("androidActuators("))
        assertEquals(setOf("ServiceHost.kt"), files("seams.actuators("))
        // The seams are replaced only by a test: no shipped source assigns them, so the shipped app always has the Android classes.
        val assigns = File("src").walkTopDown().filter { it.isFile && it.extension == "kt" && !it.path.replace('\\', '/').contains("/test") }
            .filter { Regex("""\bseams\s*=[^=]""").containsMatchIn(it.readText().lines().filterNot { l -> l.contains("var seams: OsSeams = OsSeams()") || l.contains("private val seams: ServiceSeams = ") }.joinToString("\n")) }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), assigns)
        assertEquals(setOf("ActionExecutor.kt"), files("AndroidGestures(", "AndroidGlobals(", "AndroidAppLauncher(", "AndroidKeyInput("))
    }

    @Test fun noLockPowerOrScreenshotActionAndNoClipboardAnywhereInTheApp() {
        val bad = listOf("GLOBAL_ACTION_POWER_DIALOG", "GLOBAL_ACTION_TAKE_SCREENSHOT", "ClipboardManager", "ClipData", "primaryClip", "ACTION_PASTE", "ACTION_COPY", "ACTION_CUT")
        assertEquals(emptySet<String>(), files(*bad.toTypedArray()))
        // the lock screen and the headset-hook key are global actions of phase C5, in the one file that maps them, and reachable only from a `device` line (core scan)
        assertEquals(setOf("ActionExecutor.kt"), files("GLOBAL_ACTION_LOCK_SCREEN"))
        assertEquals(setOf("ActionExecutor.kt"), files("GLOBAL_ACTION_KEYCODE_HEADSETHOOK"))
    }

    @Test fun theEditingKeysAreGuardedByTheSdkLevel() {
        val c = code(File("src/main/kotlin/dev/updraft/android/service/ActionExecutor.kt").readText())
        val keys = c.substringAfter("class AndroidKeyInput").substringBefore("fun androidActuators")
        assertEquals(4, Regex("""SDK_INT < Build\.VERSION_CODES\.TIRAMISU\) return false""").findAll(keys).count())
    }

    @Test fun theModelMayActFlagIsTrueOnlyInTheFullFlavorsSources() {
        val offenders = sources.filter { f ->
            val c = code(f.readText())
            (c.contains("modelMayAct = true") || c.contains("modelDrives = true") || Regex("""surface\([^)]*,\s*true\)""").containsMatchIn(c)) && !f.invariantSeparatorsPath.contains("src/full/")
        }.map { rel(it) }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun theModelDriveSessionClassIsOnlyInTheFullFlavor() {
        val owners = sources.filter { code(it.readText()).contains("class ModelDriveSession") }.map { it.invariantSeparatorsPath }
        assertEquals(1, owners.size)
        assertTrue(owners[0], owners[0].contains("src/full/"))
        for (f in sources.filter { !it.invariantSeparatorsPath.contains("src/full/") }) assertTrue(f.name, !code(f.readText()).contains("ModelDriveSession"))
    }

    @Test fun theStandardSessionNeverGivesTheModelTheExecutor() {
        val c = code(File("src/main/kotlin/dev/updraft/android/service/DeviceSession.kt").readText())
        assertTrue(c.contains("modelDrives = false"))
        assertTrue(c.contains("mode == Mode.DRIVE && !modelDrives) emptyFlow()"))
    }

    @Test fun noLoggingAnywhereInTheActSide() {
        val banned = listOf("android.util.Log", "Log.d(", "Log.i(", "Log.w(", "Log.e(", "println(", "printStackTrace")
        val bad = files(*banned.toTypedArray(), from = sources.filter { rel(it).startsWith("dev/updraft/android/service/") })
        assertEquals(emptySet<String>(), bad)
    }

    @Test fun theScannerFindsEachActingWord() {
        for (w in acting) assertEquals(w, setOf("probe.kt"), files(w, from = listOf(File.createTempFile("probe", ".kt").also { it.writeText("x.$w") ; it.deleteOnExit() }.let { f -> File(f.parentFile, "probe.kt").also { p -> p.writeText("x.$w"); p.deleteOnExit() } })))
    }

    // ---- the device seam (docs/PHONE-COVERAGE-SPEC.md 5.4, phase C3) ----

    @Test fun theOsCallsOfTheDeviceActionsAreOnlyInTheDeviceActuatorsFile() {
        val calls = arrayOf("adjustStreamVolume(", "setStreamVolume(", "dispatchMediaKeyEvent(", "setTorchMode(", "getCameraIdList", "cameraIdList")
        assertEquals(setOf("DeviceActuators.kt"), files(*calls))
    }

    @Test fun theDeviceControlsAreBuiltOnlyWhereTheActuatorsAre() {
        assertEquals(setOf("ActionExecutor.kt", "DeviceActuators.kt"), files("AndroidDeviceControls("))
        assertEquals(setOf("ActionExecutor.kt"), files("AndroidDeviceControls(", from = sources.filter { it.name != "DeviceActuators.kt" }))
    }

    @Test fun theDeviceActuatorsAddNoPermissionAndNoLogging() {
        val c = code(File("src/main/kotlin/dev/updraft/android/service/DeviceActuators.kt").readText())
        for (w in listOf("checkSelfPermission", "requestPermissions", "Manifest.permission", "Log.")) assertTrue(w, !c.contains(w))
        // the one start of an activity, in the one class that wraps it
        assertEquals(1, Regex("""startActivity\(""").findAll(c).count())
        assertTrue(c.contains("override fun start(intent: Intent) = context.startActivity(intent)"))
    }

    @Test fun theIntentsOfTheHandOffCatalogueAreBuiltOnlyInDeviceActuatorsAndHaveNoTemplateOutsideTheCatalogue() {
        assertEquals(setOf("DeviceActuators.kt"), files("HandOffIntents.build(", "Intent(Intent.ACTION_DIAL", "Intent(AlarmClock.", "ACTION_SENDTO"))
        val c = code(File("src/main/kotlin/dev/updraft/android/service/DeviceActuators.kt").readText())
        // never in the catalogue (spec 5.3): the home page of Settings, the app list, security, privacy, accessibility, write settings, notification policy, home, input method,
        // developer options, device admin, unknown sources, calling, sharing, deleting, uninstalling, and a file, content, intent, market or custom-scheme VIEW
        val never = listOf(
            "ACTION_SETTINGS", "ACTION_APPLICATION_SETTINGS", "ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS", "ACTION_SECURITY_SETTINGS", "ACTION_PRIVACY_SETTINGS", "ACTION_ACCESSIBILITY_SETTINGS",
            "ACTION_MANAGE_WRITE_SETTINGS", "ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS", "ACTION_HOME_SETTINGS", "ACTION_INPUT_METHOD_SETTINGS", "ACTION_APPLICATION_DEVELOPMENT_SETTINGS",
            "ACTION_MANAGE_UNKNOWN_APP_SOURCES", "ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", "ACTION_APP_NOTIFICATION_SETTINGS", "ACTION_CALL", "ACTION_SEND", "ACTION_SEND_MULTIPLE",
            "ACTION_DELETE", "ACTION_UNINSTALL_PACKAGE", "ACTION_INSTALL_PACKAGE", "ACTION_CHOOSER", "ACTION_PICK", "ACTION_GET_CONTENT", "ACTION_OPEN_DOCUMENT", "ACTION_MANAGE_APP_PERMISSIONS",
            "ACTION_ADD_ACCOUNT", "ACTION_SYNC_SETTINGS", "ACTION_VPN_SETTINGS", "ACTION_REQUEST_SET_AUTOFILL_SERVICE",
        )
        for (n in never) assertTrue(n, !Regex("""\b$n\b""").containsMatchIn(c))
        // an intent from text is only ever the fixed template: no package, component, class, selector, category, clip data or grant, and the one flag is NEW_TASK
        for (w in listOf("setPackage(", "setComponent(", "setClassName(", "setClass(", "setSelector(", "addCategory(", "setClipData(", "FLAG_GRANT", "ACTION_VIEW, Uri.parse(\"file", "content://", "intent://", "market://", "setData(Uri.parse(")) {
            assertTrue(w, !c.contains(w))
        }
        assertEquals(1, Regex("""addFlags\(""").findAll(c).count())
        assertTrue(c.contains(".addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)"))
        assertEquals("no URI is parsed from text: the schemes are fixed and the text is encoded into one query", 0, Regex("""Uri\.parse\(""").findAll(c).count())
        assertTrue(c.contains("Uri.Builder().scheme(\"geo\").encodedOpaquePart(\"0,0?q=\" + Uri.encode(query))"))
    }

    @Test fun onlyThePanelSwitchesTheGroupsOfThisPhone() {
        // changed by touch in Updraft's own screen (D6, D7, C-7): the model, the service, intents, workflows and notifications never reach the setter
        assertEquals(setOf("AppController.kt", "AppsPanel.kt"), files("toggleControl("))
        assertEquals(setOf("AppController.kt"), files("setControl("))
    }
}
