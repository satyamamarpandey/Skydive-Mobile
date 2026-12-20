package dev.updraft.core.act

import dev.updraft.core.commands.Element
import dev.updraft.core.driver.Frame
import dev.updraft.core.driver.ImageReason
import dev.updraft.core.driver.Screen
import dev.updraft.core.driver.ScreenKind
import dev.updraft.core.policy.DeviceSwitches
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.AppProfiles
import dev.updraft.core.screen.NodeLabeller
import dev.updraft.core.screen.ReaderBudget
import dev.updraft.core.screen.RecordedScreens
import dev.updraft.core.screen.ScreenFx
import dev.updraft.core.screen.ScreenReader
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase A12, docs/NATIVE-APPS-SPEC.md 4.12 and shared/spec/driver.md 10: every condition under which `DeviceSurface.image` gives no frame has a test here
 * (credential screens, sensitive, protected and not-permitted apps, the launcher, `read` off, the capture switch, a locked phone or a display that is off,
 * the OS's secure-window error), and so do the one-a-second budget, the scaling, the rule for when a frame is asked for, and the person's own screenshot.
 */
class FramesA12Test {
    private var now = 5_000_000L
    private val frame = Frame("data:image/jpeg;base64,AAAA")

    private class Source(var result: ShotResult = ShotResult.Ok(Frame("data:image/jpeg;base64,AAAA")), var full: FullShotResult = FullShotResult.Png(byteArrayOf(1, 2, 3))) : ScreenshotSource {
        var calls = 0
        var fullCalls = 0
        override suspend fun capture(windowId: Int): ShotResult { calls++; return result }
        override suspend fun captureFull(windowId: Int): FullShotResult { fullCalls++; return full }
    }

    private fun capOn(w: DeviceWorld) = DeviceWorld(w.registry, w.permissions.copy(device = DeviceSwitches(screenCapture = true)), w.launchers)

    private fun worldReadOff(pkg: String): DeviceWorld {
        val text = File(ScreenFx.dir, "context.json").readText().replace(Regex("\"readOff\"\\s*:\\s*\\[\\s*\\]"), "\"readOff\": [\"$pkg\"]")
        return RecordedScreens.world(text)
    }

    /** The recorded screen's own state, which a test may make asleep or locked on top. */
    private class State(private val base: dev.updraft.core.screen.ScreenState) : dev.updraft.core.screen.ScreenState {
        var asleep = false
        var lockedNow = false
        override val awake: Boolean get() = base.awake && !asleep
        override val locked: Boolean get() = base.locked || lockedNow
    }

    private class Rig(val s: DeviceSurface, val rig: ActRig, val src: Source, val secure: SecureWindows, val state: State)

    private fun rig(start: String, src: Source = Source(), w: DeviceWorld = capOn(ScreenFx.world), secure: SecureWindows = SecureWindows(clock = { now })): Rig {
        val rig = ActRig(start, world = w)
        val st = State(rig.eyes.state)
        val s = DeviceSurface(
            ScreenReader(rig.eyes.windows, { w }, st, NodeLabeller(profiles = AppProfiles.load()), ReaderBudget(cacheMillis = 0)),
            rig.eyes.windows, { w }, st, rig.rec.actuators, { rig.askLevel }, true, shots = src, secure = secure, clock = { now },
        )
        return Rig(s, rig, src, secure, st)
    }

    private fun Rig.noFrame(why: String) = runBlocking {
        assertNull(why, s.image(ImageReason.LOOK))
        assertEquals("$why: the OS is not asked", 0, src.calls)
    }

    // ---------- every "no frame" condition ----------

    @Test fun aFrameIsTakenOfAReadableAppAndCountsAsReadingIt() = runBlocking {
        val r = rig("messenger-chat")
        assertNotNull(r.s.image(ImageReason.LOOK))
        assertEquals(1, r.src.calls)
        assertTrue("com.example.chat" in r.s.readFrom)
    }

    @Test fun noFrameWhenTheCaptureSettingIsOffWhichItIsByDefault() {
        assertFalse(DeviceSwitches().screenCapture)
        rig("messenger-chat", w = ScreenFx.world).noFrame("capture setting off")
    }

    @Test fun noFrameOfACredentialScreen() = rig("bank-login").noFrame("credential screen")

    @Test fun noFrameOfAWindowTheDisplayFlagsAsSecure() = rig("bank-secure-window").noFrame("secure window")

    @Test fun noFrameOfASensitiveApp() = rig("bank-accounts").noFrame("sensitive app")

    @Test fun noFrameOfAnAppWhoseReadSwitchIsOff() = rig("messenger-chat", w = capOn(worldReadOff("com.example.chat"))).noFrame("read off")

    @Test fun noFrameOfAnAppThatIsNotPermitted() = rig("not-enabled-app").noFrame("not permitted")

    @Test fun noFrameOfTheLauncher() = rig("launcher-home").noFrame("launcher")

    @Test fun noFrameOfAProtectedSurface() {
        for (id in listOf("permission-dialog", "package-installer", "updraft-own")) rig(id).noFrame(id)
    }

    @Test fun noFrameWhileThePhoneIsLocked() {
        val r = rig("messenger-chat")
        r.state.lockedNow = true
        r.noFrame("locked")
    }

    @Test fun noFrameWhileTheDisplayIsOff() {
        val r = rig("messenger-chat")
        r.state.asleep = true
        r.noFrame("display off")
    }

    @Test fun noFrameOnTheKeyguardOrADisplayOffRecording() {
        for (id in listOf("keyguard-pin", "device-locked", "display-off")) rig(id).noFrame(id)
    }

    @Test fun theOsSecureWindowErrorEndsTheRequestMarksTheWindowAndIsNeverRepeated() = runBlocking {
        val r = rig("messenger-chat", Source(ScreenshotSource.failure(ScreenshotSource.ERROR_SECURE_WINDOW)))
        assertNull(r.s.image(ImageReason.LOOK))
        assertTrue(r.secure.isSecure(1))
        now += 5_000
        assertNull(r.s.image(ImageReason.LOOK))
        assertEquals(1, r.src.calls)
        assertTrue("a frame that was refused is not reading", r.s.readFrom.isEmpty())
    }

    @Test fun anOtherFailureGivesNoFrameAndNoMark() = runBlocking {
        val r = rig("messenger-chat", Source(ScreenshotSource.failure(3)))
        assertNull(r.s.image(ImageReason.LOOK))
        assertFalse(r.secure.isSecure(1))
        assertTrue(r.s.readFrom.isEmpty())
    }

    @Test fun theDefaultSourceAndAMissingWorldGiveNoFrame() = runBlocking {
        val r = rig("messenger-chat", src = Source())
        val none = DeviceSurface(r.rig.reader, r.rig.eyes.windows, { null }, r.rig.eyes.state, r.rig.rec.actuators, { r.rig.askLevel }, true, shots = r.src)
        assertNull(none.image(ImageReason.LOOK))
        assertEquals(0, r.src.calls)
        assertTrue(ScreenshotSource.None.capture(1) is ShotResult.Failed)
    }

    // ---------- the one-a-second budget ----------

    @Test fun aSecondRequestInsideOneSecondGetsNoFrameWithoutAskingTheOs() = runBlocking {
        val r = rig("messenger-chat")
        assertNotNull(r.s.image(ImageReason.LOOK))
        now += 600
        assertNull(r.s.image(ImageReason.LOOK))
        assertEquals(1, r.src.calls)
        now += 500
        assertNotNull(r.s.image(ImageReason.LOOK))
        assertEquals(2, r.src.calls)
    }

    @Test fun aRefusalByPolicyDoesNotUseUpTheBudget() = runBlocking {
        val r = rig("launcher-home")
        assertNull(r.s.image(ImageReason.LOOK))
        r.rig.eyes.show("messenger-chat")
        assertNotNull("the launcher's refusal cost nothing", r.s.image(ImageReason.LOOK))
    }

    @Test fun theLimiterCountsAnAttemptWhateverTheOsAnswered() {
        var t = 0L
        val l = ShotLimiter({ t }, 1000)
        assertTrue(l.tryTake())
        t = 999; assertFalse(l.tryTake())
        t = 1000; assertTrue(l.tryTake())
        t = -5; assertTrue("a clock that went back does not lock it", l.tryTake())
    }

    // ---------- scaling ----------

    @Test fun aFrameIsScaledToAThousandAndTwentyFourOnTheLongSide() {
        assertEquals(461 to 1024, FrameSpec.scaledSize(1080, 2400))
        assertEquals(1024 to 461, FrameSpec.scaledSize(2400, 1080))
        assertEquals(1024 to 1024, FrameSpec.scaledSize(3000, 3000))
        assertEquals("never enlarged", 800 to 600, FrameSpec.scaledSize(800, 600))
        assertEquals(1024 to 1024, FrameSpec.scaledSize(1024, 1024))
        assertEquals(1 to 1, FrameSpec.scaledSize(0, 100))
        assertEquals("a sliver keeps at least a pixel", 1 to 1024, FrameSpec.scaledSize(1, 5000))
        assertEquals(70, FrameSpec.JPEG_QUALITY)
        assertEquals(1000L, FrameSpec.MIN_GAP_MS)
    }

    @Test fun aFrameIsAJpegDataUrlOfTheBytes() {
        assertEquals("data:image/jpeg;base64,AQID", FrameSpec.dataUrl(byteArrayOf(1, 2, 3)))
        assertEquals("image/jpeg", frame.mime)
    }

    // ---------- when a frame is asked for ----------

    private fun row(id: Int, name: String, role: String = "button", w: Int = 100, h: Int = 50, y: Int = 0) = Element.of(id, name, role, 0, y, w, h)
    private fun screen(vararg rows: Element, kind: ScreenKind = ScreenKind.PHONE, blocked: Boolean = false, credential: Boolean = false, redacted: Boolean = false) =
        Screen(kind = kind, width = 1000.0, height = 2000.0, appId = "com.example.game", elements = rows.toList(), blocked = blocked, credential = credential, redacted = redacted)

    @Test fun aTableWithFewerThanThreeNamedActionableRowsAsksForAFrame() {
        assertEquals(ImageReason.SPARSE_TABLE, FramePolicy.autoReason(screen(row(1, "Play"), row(2, "Quit")), guide = false))
        assertEquals("a nameless button does not count", ImageReason.SPARSE_TABLE, FramePolicy.autoReason(screen(row(1, "A"), row(2, "B"), row(3, "", y = 100)), false))
        assertEquals("text is not actionable", ImageReason.SPARSE_TABLE, FramePolicy.autoReason(screen(row(1, "A"), row(2, "B"), row(3, "C", role = "text")), false))
        assertNull(FramePolicy.autoReason(screen(row(1, "A"), row(2, "B", y = 60), row(3, "C", y = 120)), false))
    }

    @Test fun morethanFortyPercentOfTheWindowUnderNamelessRowsAsksForAFrame() {
        val named = listOf(row(1, "A"), row(2, "B", y = 60), row(3, "C", y = 120))
        assertEquals(ImageReason.SPARSE_TABLE, FramePolicy.autoReason(screen(*named.toTypedArray(), row(4, "", role = "canvas", w = 1000, h = 900, y = 300)), false))
        assertNull("40% exactly is not more", FramePolicy.autoReason(screen(*named.toTypedArray(), row(4, "", role = "canvas", w = 1000, h = 800, y = 300)), false))
    }

    @Test fun aGuideQuestionAlwaysAsksAndAScreenThatMayNotBeReadNeverDoes() {
        val full = arrayOf(row(1, "A"), row(2, "B", y = 60), row(3, "C", y = 120))
        assertEquals(ImageReason.GUIDE_QUESTION, FramePolicy.autoReason(screen(*full), guide = true))
        assertNull(FramePolicy.autoReason(screen(blocked = true), false))
        assertNull(FramePolicy.autoReason(screen(redacted = true), false))
        assertNull(FramePolicy.autoReason(screen(credential = true), false))
        assertNull("a photo screen is the loop's own business", FramePolicy.autoReason(screen(kind = ScreenKind.PHOTO), false))
    }

    @Test fun theAgentAsksOnlyOnANativeSurface() {
        val src = File("src/main/kotlin/dev/updraft/core/agent/Agent.kt").readText()
        assertTrue(src.contains("native -> dev.updraft.core.act.FramePolicy.autoReason(screen, mode == Mode.GUIDE)"))
    }

    // ---------- the person's own screenshot ----------

    private fun shot(r: Rig) = runBlocking { r.s.userShot() }

    @Test fun theUsersScreenshotIsTakenAtFullQualityWithoutTheModelSwitchesAndNeverEntersTheModelsView() {
        val r = rig("messenger-chat", w = ScreenFx.world) // capture switch off: it is about the model
        val s = shot(r)
        assertTrue(s is UserShot.Taken)
        assertEquals(3, (s as UserShot.Taken).png.size)
        assertEquals(1, r.src.fullCalls)
        assertEquals("not the model's frame path", 0, r.src.calls)
        assertTrue(r.s.readFrom.isEmpty())
    }

    @Test fun theUsersScreenshotOfTheLauncherAndOfAnAppThatIsOffIsAllowed() {
        assertTrue(shot(rig("launcher-home")) is UserShot.Taken)
        assertTrue(shot(rig("not-enabled-app")) is UserShot.Taken)
    }

    private fun refused(r: Rig) = (shot(r) as UserShot.Refused).why

    @Test fun theUsersScreenshotIsRefusedWhenLockedOrAsleep() {
        val a = rig("messenger-chat"); a.state.lockedNow = true
        assertEquals(ShotRefusal.LOCKED, refused(a))
        val b = rig("messenger-chat"); b.state.asleep = true
        assertEquals(ShotRefusal.LOCKED, refused(b))
        assertEquals(0, a.src.fullCalls + b.src.fullCalls)
    }

    @Test fun theUsersScreenshotIsRefusedForCredentialSecureProtectedAndSensitiveScreens() {
        assertEquals(ShotRefusal.CREDENTIAL, refused(rig("bank-login")))
        assertEquals(ShotRefusal.SENSITIVE, refused(rig("bank-accounts")))
        assertEquals(ShotRefusal.PROTECTED, refused(rig("updraft-own")))
        assertEquals(ShotRefusal.PROTECTED, refused(rig("permission-dialog")))
        val r = rig("messenger-chat"); r.secure.mark(1)
        assertEquals(ShotRefusal.SECURE, refused(r))
        assertEquals(0, r.src.fullCalls)
    }

    @Test fun theUsersScreenshotAnswersTheOsSecureErrorWithAMarkAndTheBudgetWithTooSoon() {
        val r = rig("messenger-chat", Source(full = ScreenshotSource.fullFailure(ScreenshotSource.ERROR_SECURE_WINDOW)))
        assertEquals(ShotRefusal.SECURE, refused(r))
        assertTrue(r.secure.isSecure(1))
        val q = rig("messenger-chat")
        assertTrue(shot(q) is UserShot.Taken)
        assertEquals(ShotRefusal.TOO_SOON, refused(q))
        now += 1_500
        val f = rig("messenger-chat", Source(full = FullShotResult.Failed(3)))
        assertEquals(ShotRefusal.FAILED, refused(f))
    }

    @Test fun theModelsFramesAndTheUsersScreenshotShareOneBudget() = runBlocking {
        val r = rig("messenger-chat")
        assertNotNull(r.s.image(ImageReason.LOOK))
        assertEquals(ShotRefusal.TOO_SOON, refused(r))
    }

    @Test fun theUsersScreenshotIsNeverReachableFromAModelPath() {
        val core = File("src/main/kotlin/dev/updraft/core")
        val offenders = core.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f -> f.invariantSeparatorsPath.let { !it.contains("/act/DeviceSurface.kt") && !it.contains("/act/Frames.kt") } }
            .filter { f -> Regex("\\buserShot\\b|\\bcaptureFull\\b|\\bUserShot\\b").containsMatchIn(f.readText()) }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), offenders)
    }

    // ---------- the consent dialog is a protected surface ----------

    @Test fun theMediaProjectionConsentDialogIsAProtectedSurfaceThatYieldsNoRows() {
        val sysui = "com.android.systemui"
        for (id in listOf("com.android.systemui:id/media_projection_permission_dialog", "com.android.systemui:id/screen_share_permission_dialog")) {
            val root = dev.updraft.core.screen.T.n("android.widget.FrameLayout", id = id, b = dev.updraft.core.screen.T.FULL, pkg = sysui, k = listOf(dev.updraft.core.screen.T.btn("Start now", pkg = sysui)))
            val win = dev.updraft.core.screen.T.window(root, pkg = sysui)
            assertEquals(id, dev.updraft.core.screen.ProtectedReason.SYSTEM_PROMPT, dev.updraft.core.screen.ProtectedSurfaces.reason(win, win.root, ScreenFx.world))
            val snap = dev.updraft.core.screen.T.reader(dev.updraft.core.screen.T.windows(win)).read()
            assertEquals(id, dev.updraft.core.screen.Unread.PROTECTED, snap.unread)
            assertTrue("no row to tap: the agent cannot press Start now", snap.screen.elements.isEmpty())
        }
    }

}
