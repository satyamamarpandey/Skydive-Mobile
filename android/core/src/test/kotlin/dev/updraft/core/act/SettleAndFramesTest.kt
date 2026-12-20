package dev.updraft.core.act

import dev.updraft.core.commands.Command
import dev.updraft.core.commands.CommandArgs
import dev.updraft.core.commands.Verb
import dev.updraft.core.driver.ExecResult
import dev.updraft.core.driver.Frame
import dev.updraft.core.driver.ImageReason
import dev.updraft.core.policy.DeviceSwitches
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.NodeLabeller
import dev.updraft.core.screen.AppProfiles
import dev.updraft.core.screen.ReaderBudget
import dev.updraft.core.screen.ScreenFx
import dev.updraft.core.screen.ScreenReader
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettleAndFramesTest {
    private fun cmd(v: Verb) = Command(v, CommandArgs(), v.word)
    private val ok = ExecResult(true, "")

    // ---------- settle (4.4) ----------

    @Test fun aQuietScreenSettlesAfter120Ms() = runTest {
        val s = EventSettle(clock = { currentTime })
        s.settle(cmd(Verb.TAP), ok)
        assertEquals(120L, currentTime)
    }

    @Test fun anEventPushesTheEndOutButNotPastTheCap() = runTest {
        val s = EventSettle(clock = { currentTime })
        val t = launch { }
        t.join()
        // events every 50 ms keep the screen busy until the 600 ms cap
        val noise = kotlinx.coroutines.CoroutineScope(coroutineContext).let { scope ->
            scope.launch { while (true) { kotlinx.coroutines.delay(50); s.note() } }
        }
        s.settle(cmd(Verb.TAP), ok)
        noise.cancel()
        assertEquals(600L, currentTime)
    }

    @Test fun afterOpenTheCapIs1500Ms() = runTest {
        val s = EventSettle(clock = { currentTime })
        val noise = kotlinx.coroutines.CoroutineScope(coroutineContext).let { scope ->
            scope.launch { while (true) { kotlinx.coroutines.delay(50); s.note() } }
        }
        s.settle(cmd(Verb.OPEN), ok)
        noise.cancel()
        assertEquals(1500L, currentTime)
    }

    @Test fun aShowVerbOrADryRunStepDoesNotWait() = runTest {
        EventSettle(clock = { currentTime }).settle(cmd(Verb.POINT), null)
        assertEquals(0L, currentTime)
    }

    @Test fun aSingleEventRightAfterTheActionDelaysByAboutOneQuietPeriod() = runTest {
        val s = EventSettle(clock = { currentTime })
        val n = kotlinx.coroutines.CoroutineScope(coroutineContext).let { scope -> scope.launch { kotlinx.coroutines.delay(60); s.note() } }
        s.settle(cmd(Verb.TAP), ok)
        n.join()
        assertEquals(180L, currentTime)
    }

    // ---------- frames (4.12, A4) ----------

    private fun shots(result: ShotResult): Pair<ScreenshotSource, IntArray> {
        val calls = IntArray(1)
        return ScreenshotSource { calls[0]++; result } to calls
    }

    private fun capture(w: DeviceWorld) = DeviceWorld(w.registry, w.permissions.copy(device = DeviceSwitches(screenCapture = true)), w.launchers)

    private var now = 1_000_000L

    private fun surface(start: String, src: ScreenshotSource, w: DeviceWorld = capture(ScreenFx.world), secure: SecureWindows = SecureWindows()): Pair<DeviceSurface, ActRig> {
        val rig = ActRig(start, world = w)
        val s = DeviceSurface(
            ScreenReader(rig.eyes.windows, { w }, rig.eyes.state, NodeLabeller(profiles = AppProfiles.load()), ReaderBudget(cacheMillis = 0)),
            rig.eyes.windows, { w }, rig.eyes.state, rig.rec.actuators, { rig.askLevel }, true, shots = src, secure = secure, clock = { now },
        )
        return s to rig
    }

    @Test fun aFrameIsTakenOfAPermittedAppWithCaptureOn() = runBlocking {
        val (src, calls) = shots(ShotResult.Ok(Frame("data:image/jpeg;base64,AAAA")))
        val (s, _) = surface("messenger-chat", src)
        assertNotNull(s.image(ImageReason.LOOK))
        assertEquals(1, calls[0])
    }

    @Test fun noFrameWhileTheCaptureSwitchIsOff() = runBlocking {
        val (src, calls) = shots(ShotResult.Ok(Frame("x")))
        val (s, _) = surface("messenger-chat", src, w = ScreenFx.world)
        assertNull(s.image(ImageReason.LOOK))
        assertEquals(0, calls[0])
    }

    @Test fun noFrameOfACredentialScreen() = runBlocking {
        val (src, calls) = shots(ShotResult.Ok(Frame("x")))
        val (s, _) = surface("bank-login", src)
        assertNull(s.image(ImageReason.LOOK))
        assertEquals(0, calls[0])
    }

    @Test fun noFrameOfASensitiveApp() = runBlocking {
        val (src, calls) = shots(ShotResult.Ok(Frame("x")))
        val (s, _) = surface("bank-accounts", src)
        assertNull(s.image(ImageReason.LOOK))
        assertEquals(0, calls[0])
    }

    @Test fun noFrameOfAnAppThatIsNotPermittedOrOfTheLauncherOrWithReadOff() = runBlocking {
        for (screen in listOf("not-enabled-app", "launcher-home", "permission-dialog", "updraft-own", "keyguard-pin", "device-locked")) {
            val (src, calls) = shots(ShotResult.Ok(Frame("x")))
            val (s, _) = surface(screen, src)
            assertNull(screen, s.image(ImageReason.LOOK))
            assertEquals(screen, 0, calls[0])
        }
    }

    @Test fun aSecureWindowErrorMarksTheWindowAndIsNeverRetried() = runBlocking {
        val (src, calls) = shots(ScreenshotSource.failure(ScreenshotSource.ERROR_SECURE_WINDOW))
        val secure = SecureWindows()
        val (s, _) = surface("messenger-chat", src, secure = secure)
        assertNull(s.image(ImageReason.LOOK))
        assertTrue(secure.isSecure(1))
        assertNull(s.image(ImageReason.LOOK))
        assertEquals("the second request never reaches the OS", 1, calls[0])
    }

    @Test fun anotherFailureIsNotASecureMark() = runBlocking {
        val (src, calls) = shots(ScreenshotSource.failure(3))
        val secure = SecureWindows()
        val (s, _) = surface("messenger-chat", src, secure = secure)
        assertNull(s.image(ImageReason.LOOK))
        assertFalse(secure.isSecure(1))
        now += 1_001 // the OS allows one screenshot a second
        assertNull(s.image(ImageReason.LOOK))
        assertEquals(2, calls[0])
    }

    @Test fun theDefaultSourceTakesNoFrames() = runBlocking {
        val (s, _) = surface("messenger-chat", ScreenshotSource.None)
        assertNull(s.image(ImageReason.PHOTO))
    }

    @Test fun theSecureErrorCodeIsTheSdkOnes() {
        assertEquals(6, ScreenshotSource.ERROR_SECURE_WINDOW)
        assertTrue(ScreenshotSource.failure(6) is ShotResult.SecureWindow)
        assertEquals(ShotResult.Failed(5), ScreenshotSource.failure(5))
    }

    @Test fun aSecureMarkEndsAfterItsTtlOrWhenTheWindowIsGone() {
        var now = 0L
        val w = SecureWindows({ now }, ttlMs = 1000)
        w.mark(4)
        assertTrue(w.isSecure(4))
        now = 1001
        assertFalse(w.isSecure(4))
        w.mark(5); w.mark(6)
        w.retain(setOf(6))
        assertFalse(w.isSecure(5))
        assertTrue(w.isSecure(6))
        assertEquals(1, w.size)
    }
}
