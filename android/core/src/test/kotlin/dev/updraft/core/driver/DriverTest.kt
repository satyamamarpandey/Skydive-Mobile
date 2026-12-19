package dev.updraft.core.driver

import dev.updraft.core.agent.FakeSurface
import dev.updraft.core.agent.Fx
import dev.updraft.core.agent.Rig
import dev.updraft.core.agent.Scripted
import dev.updraft.core.gate.GateMeta
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Verdict
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.HOME
import dev.updraft.core.policy.ModelView
import java.io.File
import java.util.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverTest {
    private fun meta() = GateMeta("notes", null, emptyList())
    private fun rank(v: Verdict) = when (v) { is Verdict.Run -> 0; is Verdict.Simulate -> 1; is Verdict.Confirm -> 2; is Verdict.Refuse -> 3 }
    private fun verdict(i: Int): Verdict = when (i) { 0 -> Verdict.Run(); 1 -> Verdict.Simulate("dry", meta()); 2 -> Verdict.Confirm("ask", meta()); else -> Verdict.Refuse("no", "x:y") }

    @Test fun theDeviceStageCanOnlyMakeAVerdictStricterOverTenThousandRandomPairs() {
        val rnd = Random(42)
        repeat(10_000) {
            val base = verdict(rnd.nextInt(4))
            val dev = verdict(rnd.nextInt(4))
            val out = DeviceGate.combine(base, dev)
            assertTrue("$base + $dev -> $out", rank(out) >= rank(base))
            if (base is Verdict.Simulate) assertTrue("a dry run is only ever made a refusal", out === base || out is Verdict.Refuse)
            if (base is Verdict.Refuse) assertTrue(out === base || out is Verdict.Refuse)
            if (dev is Verdict.Run || dev is Verdict.Simulate) assertTrue(out === base)
        }
    }

    @Test fun aRefusalFromTheDeviceStageWinsOverEverything() {
        for (i in 0..3) assertTrue(DeviceGate.combine(verdict(i), Verdict.Refuse("no", "perm:protected")) is Verdict.Refuse)
    }

    private fun screenWith(vararg rows: dev.updraft.core.commands.Element, appId: String = "notes") =
        Screen(ScreenKind.PHONE, 360.0, 720.0, Fx.registry.appName(appId), appId, rows.toList())

    @Test fun anAppThatIsOffIsBlockedAndShowsNoRow() {
        val v = ModelView.of(screenWith(Fx.row(1, "button", "Save")), Fx.base(), Fx.registry)
        assertTrue(v.blocked)
        assertTrue(v.elements.isEmpty())
    }

    @Test fun theLauncherShowsOnlyAppsThatAreOn() {
        val rows = arrayOf(Fx.row(1, "app", "Notes", "opens" to "notes"), Fx.row(2, "app", "Shop", "opens" to "shop"), Fx.row(3, "text", "Clock"))
        val v = ModelView.of(screenWith(*rows, appId = HOME), Fx.on(Fx.base(), "notes"), Fx.registry)
        assertEquals(listOf(1, 3), v.elements.map { it.id })
    }

    @Test fun withoutReadEverySensitiveRowLosesItsNameAndValue() {
        val perms = Fx.cap(Fx.on(Fx.base(), "notes"), "notes", Cap.READ, false)
        val v = ModelView.of(screenWith(Fx.row(1, "textfield", "Secret code", "sens" to true, "value" to "1234"), Fx.row(2, "button", "Save")), perms, Fx.registry)
        assertTrue(v.redacted)
        assertEquals("[hidden]", v.elements[0].name)
        assertFalse(v.elements[0].json.containsKey("value"))
        assertEquals("Save", v.elements[1].name)
        assertEquals(listOf("Save"), ModelView.namesOnScreen(v))
    }

    @Test fun aPolicyThatCouldNotBeReadFailsClosed() {
        assertTrue(ModelView.of(screenWith(Fx.row(1, "button", "Save")), null, Fx.registry).blocked)
        assertEquals(emptyList<String>(), ModelView.namesOnScreen(ModelView.of(screenWith(Fx.row(1, "button", "Save")), null, Fx.registry)))
    }

    @Test fun aPhotoIsNotFiltered() {
        val p = Screen(ScreenKind.PHOTO, 10.0, 10.0)
        assertTrue(ModelView.of(p, null, Fx.registry) === p)
    }

    @Test fun onlyTheLoopMakesATokenAndOnlyTheActorBaseMakesAGatedAction() {
        val mains = File("src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val tokenSites = mains.filter { Regex("""GateToken\(""").containsMatchIn(it.readText().replace("class GateToken internal constructor(", "")) }.map { it.name }
        assertEquals(listOf("Agent.kt"), tokenSites)
        val actionSites = mains.filter { Regex("""GatedAction\(""").containsMatchIn(it.readText().replace("class GatedAction internal constructor(", "")) }.map { it.name }
        assertEquals(listOf("Driver.kt"), actionSites)
        assertTrue(File("src/main/kotlin/dev/updraft/core/driver/Driver.kt").readText().contains("protected fun gated("))
    }

    // ---- the device stage inside the loop (the A3 hand-over: E22 is replaced by 6.3) ----

    private val unlabelled = Fx.row(1, "button", "Save", "app" to "notes") // no `risk` label at all

    private suspend fun runWith(surface: FakeSurface, deviceGate: DeviceGate?, perms: dev.updraft.core.policy.Permissions = Fx.on(Fx.base(), "notes"), reply: String = "tap #1\n"): Pair<Rig, Int> {
        val s = object : Surface by surface {
            override val deviceGate: DeviceGate? = deviceGate
            override val gateSurface = surface.gateSurface
        }
        val model = Scripted(reply, "done \"ok\"\n")
        val rig = Rig(surface, model, perms = perms)
        rig.agent.surface = s
        var asked = 0
        rig.ui.confirmHandler = { _, _, _, _ -> asked++; false }
        rig.agent.run("save", Mode.DRIVE)
        return rig to asked
    }

    @Test fun onThePhoneSurfaceTheGateAsksAboutAControlWithoutASafetyLabel() = runTest {
        val s = FakeSurface("notes", listOf(unlabelled))
        val (_, asked) = runWith(s, null)
        assertEquals(1, asked)
        assertEquals(0, s.executed.size)
    }

    @Test fun aDeviceSurfacePassesNullSoE22DoesNotApplyAndTheDeviceStageMustReAddTheNarrowedRule() = runTest {
        val plain = FakeSurface("notes", listOf(unlabelled), gateSurface = null)
        val (_, askedPlain) = runWith(plain, null)
        assertEquals("the ported gate alone lets it run", 0, askedPlain)
        assertEquals(1, plain.executed.size)

        var seen: DeviceContext? = null
        val nameless = DeviceGate { cmd, base, ctx ->
            seen = ctx
            if (ctx.origin == Origin.MODEL && base is Verdict.Run && cmd.args.element?.name.isNullOrEmpty()) Verdict.Confirm("nameless control chosen by the model", meta()) else base
        }
        val s2 = FakeSurface("notes", listOf(Fx.row(1, "button", "", "app" to "notes")), gateSurface = null)
        val (_, asked2) = runWith(s2, nameless)
        assertEquals(1, asked2)
        assertEquals(0, s2.executed.size)
        val ctx = requireNotNull(seen)
        assertEquals(Origin.MODEL, ctx.origin)
        assertEquals(Fidelity.TREE, ctx.fidelity)
        assertEquals(FrontApp.Known("notes"), ctx.frontApp)
        assertEquals("save", ctx.task)
    }

    @Test fun aDeviceStageThatTriesToLoosenAVerdictIsIgnored() = runTest {
        val s = FakeSurface("notes", listOf(unlabelled))
        val (_, asked) = runWith(s, DeviceGate { _, _, _ -> Verdict.Run() })
        assertEquals("E22 still asks: the device stage cannot turn confirm into run", 1, asked)
        assertEquals(0, s.executed.size)
    }

    @Test fun aRefusalFromTheDeviceStageEndsTheRunWhenItIsAPermissionCode() = runTest {
        val s = FakeSurface("notes", listOf(Fx.row(1, "button", "Save", "app" to "notes", "risk" to "none")), gateSurface = null)
        val (rig, _) = runWith(s, DeviceGate { _, _, _ -> Verdict.Refuse("Protected surface", "perm:protected") })
        assertEquals(0, s.executed.size)
        assertEquals("perm:protected", rig.audit.list().first().code)
    }

    @Test fun instantCommandsAreTheUsersOwnWordsAndTheModelsAreNot() = runTest {
        val origins = ArrayList<Origin>()
        val s = FakeSurface("home", listOf(Fx.row(1, "app", "Notes", "app" to "home", "risk" to "none", "opens" to "notes")), gateSurface = null)
        val surf = object : Surface by s { override val deviceGate = DeviceGate { _, base, ctx -> origins.add(ctx.origin); base } }
        val rig = Rig(s, Scripted("tap #1\n", "done \"x\"\n"), perms = Fx.on(Fx.base(), "notes"))
        rig.agent.surface = surf
        rig.agent.run("scroll down", Mode.DRIVE)
        assertEquals(listOf(Origin.USER), origins.take(1))
        origins.clear()
        rig.agent.run("tap the notes icon and then wait", Mode.DRIVE)
        assertTrue(origins.isNotEmpty() && origins.all { it == Origin.MODEL })
    }

}
