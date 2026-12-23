package dev.updraft.core.act

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Invariant A1 by source scan (docs/NATIVE-APPS-SPEC.md 6.6 rule 1, 7.2): only the hands act, only with a valid token, only from the Actor.
 * The scanners run on code without comments and are tested on deliberate violations.
 */
class ActScansTest {
    private val main = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun code(text: String): String {
        val noBlock = Regex("/\\*[\\s\\S]*?\\*/").replace(text, "")
        return noBlock.lines().joinToString("\n") { it.substringBefore("//") }
    }

    private fun name(f: File) = f.name

    private fun filesWith(vararg patterns: String, sources: List<File> = main): Set<String> =
        sources.filter { f -> val c = code(f.readText()); patterns.any { c.contains(it) } }.map { name(it) }.toSet()

    @Test fun onlyTheHandsCallTheOsSeams() {
        val calls = arrayOf("actuators.gestures.", "actuators.globals.", "actuators.launcher.", "actuators.keys.")
        assertEquals(setOf("AccessibilityHands.kt"), filesWith(*calls))
    }

    @Test fun onlyTheHandsCallTheDeviceSeamThatActsAndTheGateAndSurfaceOnlyReadTheCallState() {
        assertEquals(setOf("AccessibilityHands.kt"), filesWith("actuators.device.volume(", "actuators.device.mediaKey(", "actuators.device.torch(", "actuators.device.start("))
        // reading only: the audio mode (the gate and the hands) and who would handle a hand-off (the gate's judgement, the surface's resolution, the hands' last look)
        assertEquals(setOf("DeviceSurface.kt", "AccessibilityHands.kt"), filesWith("actuators.device.callState("))
        assertEquals(setOf("DeviceSurface.kt", "AccessibilityHands.kt"), filesWith("actuators.device.resolve("))
    }

    @Test fun theDeviceCatalogueHasNoIntentNoUriAndNoAndroidClass() {
        val sources = main.filter { it.invariantSeparatorsPath.contains("/core/device/") || it.name == "DeviceControls.kt" }
        assertTrue(sources.size >= 2)
        for (f in sources) {
            val c = code(f.readText())
            for (w in listOf("Intent", "Uri", "android.", "Settings.", "PackageManager", "ComponentName")) assertTrue("${f.name} mentions $w", !c.contains(w))
        }
    }

    @Test fun theProductionGateIsGivenTheSwitchesAndTheCallState() {
        val c = code(File("src/main/kotlin/dev/updraft/core/act/DeviceSurface.kt").readText())
        assertTrue(c.contains("deviceOn = { cap -> world()?.permissions?.controls?.has(cap) == true }"))
        assertTrue(c.contains("callState = { actuators.device.callState() }"))
    }

    @Test fun aDeviceLineIsRefusedForAnyoneButThePersonInTheGateSource() {
        val c = code(File("src/main/kotlin/dev/updraft/core/act/DeviceGates.kt").readText())
        assertTrue(c.contains("if (ctx.origin != Origin.USER) return refuse("))
        // the check comes before anything can run it and before the switch is even read
        assertTrue(c.indexOf("if (ctx.origin != Origin.USER) return refuse(") < c.indexOf("deviceOn(call.cap)"))
    }

    @Test fun onlyTheHandsPerformNodeActions() {
        assertEquals(setOf("AccessibilityHands.kt"), filesWith(".perform(NodeAction.", "perform(NodeAction."))
    }

    @Test fun onlyTheActorCallsTheHands() {
        assertEquals(setOf("Actor.kt"), filesWith("hands.perform(", "hands.perform "))
    }

    @Test fun onlyTheActorMakesAGatedAction() {
        assertEquals(setOf("Actor.kt"), filesWith("gated(cmd"))
        val ctor = filesWith("GatedAction(")
        assertEquals(setOf("Driver.kt"), ctor)
    }

    @Test fun onlyTheAgentMintsATokenAndOnlyTheActorSubclassesTheBase() {
        assertEquals(setOf("Agent.kt"), filesWith("GateToken("))
        assertEquals(setOf("Actor.kt"), filesWith(": ActorBase()", ": ActorBase {"))
    }

    @Test fun theOneTokenlessMoveIsTheRetreatHomeAndItDoesNothingElse() {
        assertEquals(setOf("AccessibilityHands.kt", "DeviceSurface.kt"), filesWith("containHome"))
        val hands = code(File("src/main/kotlin/dev/updraft/core/act/AccessibilityHands.kt").readText())
        val body = hands.substringAfter("fun containHome()").substringBefore("override suspend fun perform")
        assertTrue(body.contains("GlobalAction.HOME"))
        for (w in listOf("GlobalAction.BACK", "launcher", "gestures", "keys", "perform(NodeAction")) assertTrue(w, !body.contains(w))
        assertEquals(1, Regex("""\.containHome\(""").findAll(code(File("src/main/kotlin/dev/updraft/core/act/DeviceSurface.kt").readText())).count())
    }

    @Test fun theHandsOfTheAndroidDriverIsOneClassAndNothingElseImplementsHands() {
        assertEquals(setOf("AccessibilityHands.kt"), filesWith(": Hands {", ": Hands,"))
    }

    @Test fun theDeviceGateIsBuiltOnlyBySurfaceAndTheModelFlagIsNeverATrueLiteralInTheCore() {
        assertEquals(setOf("DeviceSurface.kt"), filesWith("NativeDeviceGate(ask"))
        for (f in main) assertTrue(name(f), !code(f.readText()).contains("modelMayAct = true"))
    }

    @Test fun noGlobalActionLocksPowersOffOrTakesAScreenshot() {
        val seams = code(File("src/main/kotlin/dev/updraft/core/act/Seams.kt").readText())
        val enum = seams.substringAfter("enum class GlobalAction").substringBefore("\n")
        for (w in listOf("LOCK", "POWER", "SCREENSHOT")) assertTrue(w, !enum.contains(w))
    }

    @Test fun theActPackageHasNoAndroidImportNoClipboardAndNoLogging() {
        val act = main.filter { it.invariantSeparatorsPath.contains("/core/act/") }
        assertTrue(act.size >= 9)
        for (f in act) {
            val c = code(f.readText())
            for (w in listOf("import android.", "ClipboardManager", "ClipData", "primaryClip", "println(", "printStackTrace", "System.out", "android.util.Log")) assertTrue("${f.name}: $w", !c.contains(w))
        }
    }

    @Test fun theScannersFindEachConstruct() {
        val bad = File.createTempFile("scan", ".kt").also { it.writeText("class X { fun f() { actuators.gestures.tap(1, 2); hands.perform(a); n.perform(NodeAction.CLICK); val t = GateToken(a); gated(cmd, t) } }") }
        try {
            val one = listOf(bad)
            assertEquals(setOf(bad.name), filesWith("actuators.gestures.", sources = one))
            assertEquals(setOf(bad.name), filesWith("hands.perform(", sources = one))
            assertEquals(setOf(bad.name), filesWith("perform(NodeAction.", sources = one))
            assertEquals(setOf(bad.name), filesWith("GateToken(", sources = one))
            assertEquals(setOf(bad.name), filesWith("gated(cmd", sources = one))
        } finally {
            bad.delete()
        }
        assertEquals(emptySet<String>(), filesWith("hands.perform(", sources = listOf(File.createTempFile("comment", ".kt").also { it.writeText("// hands.perform(a)\n/* actuators.gestures.tap */ val a = 1"); it.deleteOnExit() })))
    }
}
