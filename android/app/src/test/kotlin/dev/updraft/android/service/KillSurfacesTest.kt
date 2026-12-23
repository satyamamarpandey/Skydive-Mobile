package dev.updraft.android.service

import android.content.Intent
import dev.updraft.android.UpdraftAccessibilityService
import dev.updraft.android.UpdraftTileService
import dev.updraft.core.kill.GestureClock
import dev.updraft.core.kill.KillSwitch
import dev.updraft.core.kill.StopControl
import dev.updraft.core.kill.TouchPause
import dev.updraft.core.kill.VolumeKeyDetector
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A14 and 4.6: the tile, the notification actions, the volume keys and the Stop pill can only stop or pause; none starts a run or carries text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KillSurfacesTest {
    private val log = ArrayList<String>()

    private fun controls(running: Boolean = true): ServiceControls {
        val kill = KillSwitch(stopAgent = { log.add("stop") }, pauseAgent = { log.add("pause") }, goDormant = { log.add("dormant") })
        return ServiceControls(kill, VolumeKeyDetector(kill), TouchPause(kill, GestureClock()) { running }, GestureClock(), { running }, { running })
    }

    private fun set(c: ServiceControls?) {
        val f = UpdraftAccessibilityService::class.java.getDeclaredField("controls")
        f.isAccessible = true
        f.set(null, c)
    }

    private fun tile() = Robolectric.buildService(UpdraftTileService::class.java).create().get()

    private fun start(t: UpdraftTileService, i: Intent?) = t.onStartCommand(i, 0, 1)

    @Test fun theStopActionStopsTheRun() {
        set(controls())
        start(tile(), Intent(KillActions.STOP))
        assertEquals(listOf("stop"), log)
        set(null)
    }

    @Test fun anUnknownActionDoesNothing() {
        set(controls())
        start(tile(), Intent("com.evil.START").putExtra("text", "send money"))
        start(tile(), Intent())
        start(tile(), null)
        assertEquals(emptyList<String>(), log)
        set(null)
    }

    @Test fun theExtrasOfAStopIntentAreNeverRead() {
        set(controls())
        start(tile(), Intent(KillActions.STOP).putExtra("task", "pay the bill"))
        assertEquals(listOf("stop"), log)
        set(null)
    }

    @Test fun theServiceIsNotStickyAfterAKillAction() {
        set(null)
        assertEquals(android.app.Service.START_NOT_STICKY, start(tile(), Intent(KillActions.STOP)))
    }

    @Test fun withNoServiceConnectedAKillActionIsHarmless() {
        set(null)
        start(tile(), Intent(KillActions.STOP))
        assertEquals(emptyList<String>(), log)
    }

    @Test fun aTileTapSwitchesTheAgentOffAndNeverOn() {
        set(controls())
        tile().onClick()
        assertEquals(listOf("stop", "dormant"), log)
        set(null)
    }

    @Test fun theTileHasNoPathToStartAnything() {
        val src = File("src/main/kotlin/dev/updraft/android/UpdraftTileService.kt").readText()
        for (w in listOf("Utterance", "Agent", "DeviceSession", "startActivity", "run(", "getStringExtra", "extras", "getExtra")) assertFalse(w, src.contains(w))
    }

    @Test fun theNotificationFileHoldsOnlyTwoFixedImmutableActions() {
        val src = File("src/main/kotlin/dev/updraft/android/service/KillNotifications.kt").readText()
        assertTrue(src.contains("FLAG_IMMUTABLE"))
        assertTrue(src.contains("PendingIntent.getService"))
        assertFalse(src.contains("putExtra") || src.contains("setData") || src.contains("Utterance"))
        assertEquals(setOf(KillActions.STOP, KillActions.END_HANDS_FREE), setOf("dev.updraft.android.action.STOP", "dev.updraft.android.action.END_HANDS_FREE"))
    }

    @Test fun serviceControlsAreAStopControlAndNothingMore() {
        assertTrue(StopControl::class.java.isAssignableFrom(ServiceControls::class.java))
        val src = File("src/main/kotlin/dev/updraft/android/service/ServiceControls.kt").readText()
        assertFalse(src.contains("Utterance") || src.contains("Agent"))
    }

    @Test fun noKillSurfaceFileImportsAnythingThatStartsARun() {
        for (f in listOf("UpdraftTileService.kt", "service/KillNotifications.kt", "service/ServiceControls.kt")) {
            val src = File("src/main/kotlin/dev/updraft/android/$f").readText()
            assertFalse(f, Regex("""import dev\.updraft\.core\.agent\.""").containsMatchIn(src))
            assertFalse(f, src.contains("import dev.updraft.android.service.DeviceSession"))
        }
    }

    @Test fun onlyTheScreensAndTheVoiceCodeMayMakeAnUtterance() {
        val callers = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { Regex("""Utterance\.(spoken|typed)\(""").containsMatchIn(it.readText().lines().joinToString("\n") { l -> l.substringBefore("//") }) }
            .map { it.invariantSeparatorsPath.substringAfter("kotlin/") }.toList()
        // Phase A10 adds `voice/`; the screens of the app are `ui/`. Nothing else, and in A9 nothing yet.
        for (c in callers) assertTrue(c, c.startsWith("dev/updraft/android/ui/") || c.startsWith("dev/updraft/android/voice/"))
    }

    @Test fun theClauseDoorTakesAnUtteranceAndNoKillSurfaceReachesIt() {
        val link = File("src/main/kotlin/dev/updraft/android/service/RunPort.kt").readText()
        assertTrue(link.contains("fun startClause(u: Utterance"))
        for (f in listOf("UpdraftTileService.kt", "service/KillNotifications.kt", "service/ServiceControls.kt")) {
            val src = File("src/main/kotlin/dev/updraft/android/$f").readText()
            assertFalse(f, src.contains("startClause") || src.contains("holdReason") || src.contains("showCaption"))
        }
    }

    @Test fun theFullFlavorFileThatRunsTheModelTakesAnUtteranceToo() {
        val src = File("src/full/kotlin/dev/updraft/android/service/ModelDriveSession.kt").readText()
        assertTrue(src.contains("fun run(task: Utterance"))
    }

    @Test fun theServiceHostNeverBuildsAnUtterance() {
        assertFalse(File("src/main/kotlin/dev/updraft/android/service/ServiceHost.kt").readText().contains("Utterance."))
    }
}
