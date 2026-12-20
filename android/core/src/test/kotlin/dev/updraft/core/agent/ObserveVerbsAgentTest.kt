package dev.updraft.core.agent

import dev.updraft.core.driver.ImageReason
import dev.updraft.core.gate.Mode
import dev.updraft.core.policy.Cap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `waitfor`, `expect` and `look` (spec 4.11, 4.13). A3 carry-over (1): they are compared only against the policy-filtered model
 * view, never the raw tree.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ObserveVerbsAgentTest {
    private val save = Fx.row(1, "button", "Save note", "app" to "notes", "risk" to "none")
    private val secret = Fx.row(2, "text", "Secret code 4821", "app" to "notes", "risk" to "none", "sens" to true)

    private fun rig(perms: dev.updraft.core.policy.Permissions, vararg replies: String, els: List<dev.updraft.core.commands.Element> = listOf(save, secret)): Pair<Rig, FakeSurface> {
        val s = FakeSurface("notes", els)
        return Rig(s, Scripted(*replies), perms = perms, native = true) to s
    }

    @Test fun expectPassesForAVisibleNameCaseAndAccentInsensitively() = runTest {
        val (r, _) = rig(Fx.on(Fx.base(), "notes"), "expect \"SAVE\"\ndone \"ok\"\n")
        val res = r.agent.run("check", Mode.DRIVE)
        assertTrue(res.summary, res.ok)
    }

    @Test fun expectFailsAndEndsTheRunWhenTheTextIsNotThere() = runTest {
        val (r, s) = rig(Fx.on(Fx.base(), "notes"), "expect \"Delete everything\"\ntap #1\n")
        val res = r.agent.run("check", Mode.DRIVE)
        assertFalse(res.ok)
        assertTrue(res.summary.startsWith("stopped: "))
        assertEquals(0, s.executed.size)
    }

    @Test fun expectCannotSeeARowTheModelMayNotReadSoItCannotProbeForSecrets() = runTest {
        val noRead = Fx.cap(Fx.on(Fx.base(), "notes"), "notes", Cap.READ, false)
        val (r, _) = rig(noRead, "expect \"Secret code\"\ndone \"found\"\n")
        val res = r.agent.run("check", Mode.DRIVE)
        assertFalse("the hidden row has no name to match", res.ok)
        val (r2, _) = rig(Fx.on(Fx.base(), "notes"), "expect \"Secret code\"\ndone \"found\"\n")
        assertTrue("with read on the same text matches", r2.agent.run("check", Mode.DRIVE).ok)
    }

    @Test fun waitforCannotSeeABlockedAppEither() = runTest {
        val (r, _) = rig(Fx.base(), "waitfor \"Save\" 500\n")
        val res = r.agent.run("check", Mode.DRIVE)
        assertFalse(res.ok)
    }

    @Test fun waitforPollsEveryHundredMillisecondsUntilTheTextAppears() = runTest {
        val s = FakeSurface("notes", emptyList())
        s.onSnapshot = { sf, n -> if (n >= 4) sf.elements = listOf(Fx.row(1, "button", "Done", "app" to "notes", "risk" to "none")) }
        val r = Rig(s, Scripted("waitfor \"Done\" 5000\ndone \"saw it\"\n"), perms = Fx.on(Fx.base(), "notes"), native = true)
        val res = r.agent.run("wait", Mode.DRIVE)
        assertTrue(res.summary, res.ok)
        assertEquals("saw it", res.summary)
        assertTrue("virtual time ${currentTime}", currentTime in 200..400)
    }

    @Test fun waitforEndsTheRunAtItsLimit() = runTest {
        val (r, _) = rig(Fx.on(Fx.base(), "notes"), "waitfor \"Nothing like this\" 1000\n", els = listOf(save))
        val res = r.agent.run("wait", Mode.DRIVE)
        assertFalse(res.ok)
        assertTrue(currentTime in 1000..1200)
    }

    private val full = listOf(save, Fx.row(3, "button", "Open note", "app" to "notes", "risk" to "none"), Fx.row(4, "button", "Share note", "app" to "notes", "risk" to "none"))

    @Test fun lookAsksForAFrameOnTheNextTurnOnly() = runTest {
        val (r, s) = rig(Fx.on(Fx.base(), "notes"), "look\n", "done \"ok\"\n", els = full)
        r.agent.run("see", Mode.DRIVE)
        assertEquals(listOf(ImageReason.LOOK), s.frames)
        assertEquals(2, r.model.calls.size)
        assertEquals(null, r.model.calls[0].image)
        assertNotNull(r.model.calls[1].image)
    }

    @Test fun guideModeRefusesTheObserveVerbsAsTheGateDoes() = runTest {
        val (r, _) = rig(Fx.on(Fx.base(), "notes"), "waitfor \"x\" 100\n")
        val res = r.agent.run("see", Mode.GUIDE)
        assertFalse(res.ok)
        assertTrue(res.summary.contains("Guide mode shows and never acts"))
    }

    // ---- 4.12: when the planner asks for a frame by itself (native surfaces only; the surface still decides) ----

    @Test fun aSparseTableOnANativeSurfaceAsksForAFrameWithTheFirstTurn() = runTest {
        val (r, s) = rig(Fx.on(Fx.base(), "notes"), "done \"ok\"\n", els = listOf(save))
        r.agent.run("see", Mode.DRIVE)
        assertEquals(listOf(ImageReason.SPARSE_TABLE), s.frames)
        assertTrue(r.model.calls[0].image != null)
    }

    @Test fun aTableWithThreeNamedRowsAsksForNoFrame() = runTest {
        val (r, s) = rig(Fx.on(Fx.base(), "notes"), "done \"ok\"\n", els = full)
        r.agent.run("see", Mode.DRIVE)
        assertEquals(emptyList<ImageReason>(), s.frames)
        assertEquals(null, r.model.calls[0].image)
    }

    @Test fun aGuideTaskAsksForAFrame() = runTest {
        val (r, s) = rig(Fx.on(Fx.base(), "notes"), "say \"here\"\ndone \"ok\"\n", els = full)
        r.agent.run("where is share", Mode.GUIDE)
        assertEquals(listOf(ImageReason.GUIDE_QUESTION), s.frames)
    }

    @Test fun aSurfaceThatIsNotNativeNeverAsksOnItsOwn() = runTest {
        val s = FakeSurface("notes", listOf(save))
        val r = Rig(s, Scripted("done \"ok\"\n"), perms = Fx.on(Fx.base(), "notes"), native = false)
        r.agent.run("see", Mode.DRIVE)
        assertEquals(emptyList<ImageReason>(), s.frames)
    }
}
