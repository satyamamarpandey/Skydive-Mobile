package dev.updraft.core.act

import dev.updraft.core.driver.Fidelity
import dev.updraft.core.driver.FrontApp
import dev.updraft.core.policy.AppCategory
import dev.updraft.core.policy.AppRef
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.policy.DeviceSwitches
import dev.updraft.core.policy.Permissions
import dev.updraft.core.screen.AppProfiles
import dev.updraft.core.screen.NodeLabeller
import dev.updraft.core.screen.ReaderBudget
import dev.updraft.core.screen.ScreenReader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The device surface the planner loop is given: what it reads, what it remembers for the cross-app rule, and what it falls back to. */
class SurfaceTest {
    @Test fun aDeviceSurfaceHasNoGateSurfaceSoTheNarrowedRuleIsTheDeviceGatesAlone() {
        val r = ActRig("messenger-chat")
        assertNull(r.surface.gateSurface)
        assertEquals(Fidelity.TREE, r.surface.fidelity)
        assertNotNull(r.surface.deviceGate)
    }

    @Test fun theFrontAppIsAlwaysAFreshQuery() {
        val r = ActRig("messenger-chat")
        assertEquals(FrontApp.Known("com.example.chat"), r.surface.currentApp())
        r.eyes.show("launcher-home")
        assertEquals(FrontApp.Known("home"), r.surface.currentApp())
        r.eyes.show("device-locked")
        assertEquals(FrontApp.Unknown, r.surface.currentApp())
    }

    @Test fun aTapAtAPointResolvesToTheActionableRowUnderIt() {
        val r = ActRig("messenger-chat")
        val t = r.surface.resolve(r.cmd("tap 80 2140"))
        assertEquals("Attach", t?.name)
    }

    @Test fun aTapAtAPointWithNoRowUnderItResolvesToNothing() {
        assertNull(ActRig("messenger-chat").surface.resolve(r("tap 600 1000")))
    }

    private fun r(line: String): dev.updraft.core.commands.Command = ActRig("messenger-chat").cmd(line)

    @Test fun theSmallestRowUnderThePointWins() {
        val rows = listOf(
            dev.updraft.core.commands.Element.of(1, "Big", "button", 0, 0, 500, 500),
            dev.updraft.core.commands.Element.of(2, "Small", "button", 100, 100, 50, 50),
            dev.updraft.core.commands.Element.of(3, "Label", "text", 100, 100, 10, 10),
        )
        assertEquals("Small", Targets.rowAt(rows, 120.0, 120.0)?.name)
        assertEquals("Big", Targets.rowAt(rows, 400.0, 400.0)?.name)
        assertNull(Targets.rowAt(rows, 900.0, 900.0))
    }

    @Test fun aNameResolvesOnlyWhenExactlyOneControlFits() {
        val r = ActRig("messenger-chat")
        assertNotNull(r.surface.resolve(r.cmd("tap \"Attach\"")))
        assertNull(r.surface.resolve(r.cmd("tap \"No such control\"")))
    }

    @Test fun theFocusedFieldIsReadLive() {
        val r = ActRig("mail-compose")
        assertEquals("Compose email", r.surface.focused()?.name)
        r.eyes.show("messenger-chat")
        assertNull(r.surface.focused())
    }

    @Test fun snapshotsAreRawAndRememberWhatSensitiveContentTheModelSaw() = runBlocking {
        val r = ActRig("messenger-chat")
        val raw = r.surface.snapshot()
        assertTrue(raw.elements.isNotEmpty())
        assertEquals(setOf("com.example.chat"), r.surface.readFrom)
    }

    @Test fun nothingIsRememberedWhenReadIsOffForTheApp() = runBlocking {
        val w = ActRig("messenger-chat").world
        val off = DeviceWorld(w.registry, dev.updraft.core.policy.DevicePolicy(w.registry).setCap(w.permissions, "com.example.chat", Cap.READ, false), w.launchers)
        val r = ActRig("messenger-chat", world = off)
        r.surface.snapshot()
        assertTrue(r.surface.readFrom.isEmpty())
    }

    @Test fun nothingIsRememberedFromACredentialScreenOrALauncher() = runBlocking {
        val r = ActRig("bank-login")
        r.surface.snapshot()
        r.eyes.show("launcher-home")
        r.surface.snapshot()
        assertTrue(r.surface.readFrom.isEmpty())
    }

    @Test fun aNewRunStartsWithAnEmptyMemory() = runBlocking {
        val r = ActRig("messenger-chat")
        r.surface.snapshot()
        r.surface.newRun()
        assertTrue(r.surface.readFrom.isEmpty())
    }

    @Test fun withoutAWorldEveryAppIsUnknownAndProtected() {
        val rig = ActRig("messenger-chat")
        val s = DeviceSurface(rig.reader, rig.eyes.windows, { null }, rig.eyes.state, rig.rec.actuators, { rig.askLevel }, true)
        assertEquals(AppCategory.PROTECTED, s.registry.category("com.example.chat"))
        assertNull(s.registry.resolveApp("Chat"))
        assertFalse(s.registry.offers("com.example.chat", Cap.READ))
        assertEquals("x", s.registry.label("x"))
        assertNull(s.permissions())
        assertEquals("Apps you may use: none.", s.deviceAccess(Permissions()))
    }

    @Test fun withoutAWorldNothingRuns() = runBlocking {
        val rig = ActRig("messenger-chat")
        val s = DeviceSurface(rig.reader, rig.eyes.windows, { null }, rig.eyes.state, rig.rec.actuators, { rig.askLevel }, true)
        val c = rig.cmd("tap #2")
        val t = s.resolve(c)
        val res = s.execute(c, rig.token(c, t), dev.updraft.core.driver.ExecOpts())
        assertFalse(res.ok)
        assertTrue(rig.nothingActed())
    }

    @Test fun theRegistryOfTheWorldAnswersWhenThereIsOne() {
        val r = ActRig("messenger-chat")
        assertEquals(AppRef.App("com.example.chat"), r.surface.registry.resolveApp("Chat"))
        assertEquals(AppCategory.SENSITIVE, r.surface.registry.category("com.bigbank.mobile"))
    }

    @Test fun theAccessLineNamesTheAppsThatAreOn() {
        val r = ActRig("messenger-chat")
        assertTrue(r.surface.deviceAccess(r.world.permissions).contains("Chat"))
    }

    @Test fun theCaptureSwitchIsOffByDefault() {
        assertFalse(ActRig("messenger-chat").world.permissions.device.screenCapture)
        assertFalse(DeviceSwitches().screenCapture)
    }

    @Test fun aReaderMadeBeforeASwapSeesTheNewScreenOnTheNextRead() {
        val rig = ActRig("messenger-chat")
        val reader = ScreenReader(rig.eyes.windows, { rig.world }, rig.eyes.state, NodeLabeller(profiles = AppProfiles.load()), ReaderBudget(cacheMillis = 0))
        assertEquals("com.example.chat", reader.read().pkg)
        rig.eyes.show("shop-home")
        assertEquals("com.example.shop", reader.read().pkg)
    }

    @Test fun aHiddenRowIsFoundAgainByRoleAndPlaceAndGivesTheLiveRow() {
        val r = ActRig("bank-accounts")
        val live = r.elements()
        val hidden = dev.updraft.core.commands.Element(kotlinx.serialization.json.JsonObject(live[0].json.toMutableMap().also {
            it["name"] = kotlinx.serialization.json.JsonPrimitive("[hidden]"); it["hidden"] = kotlinx.serialization.json.JsonPrimitive(true)
        }))
        val found = r.reader.resolveIn(r.reader.read(), dev.updraft.core.commands.Command(dev.updraft.core.commands.Verb.TAP, dev.updraft.core.commands.CommandArgs(element = hidden), "tap #1"))
        assertEquals(live[0].name, found?.name)
        assertTrue(found!!.name != "[hidden]")
    }

    @Test fun aHiddenRowThatMovedIsNotFound() {
        val r = ActRig("bank-accounts")
        val live = r.elements()
        val moved = dev.updraft.core.commands.Element(kotlinx.serialization.json.JsonObject(live[0].json.toMutableMap().also {
            it["hidden"] = kotlinx.serialization.json.JsonPrimitive(true); it["y"] = kotlinx.serialization.json.JsonPrimitive(((live[0].y ?: 0.0) + 300).toInt())
        }))
        assertNull(r.reader.resolveIn(r.reader.read(), dev.updraft.core.commands.Command(dev.updraft.core.commands.Verb.TAP, dev.updraft.core.commands.CommandArgs(element = moved), "tap #1")))
    }

    @Test fun anInstalledPackageNeverAppearsInAnOpenResult() = runBlocking {
        val r = ActRig("launcher-home")
        assertFalse(r.run("open \"dev.updraft.android\"").ok)
        assertFalse(r.run("open \"Updraft\"").ok)
        assertTrue(r.nothingActed())
    }
}
