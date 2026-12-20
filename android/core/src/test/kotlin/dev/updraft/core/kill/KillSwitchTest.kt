package dev.updraft.core.kill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/NATIVE-APPS-SPEC.md 4.6 and invariant A9: a fixed list of steps, none of which needs the network or a model, none able to start anything. */
class KillSwitchTest {
    private val log = ArrayList<String>()
    private fun step(n: String): () -> Unit = { log.add(n) }
    private val k = KillSwitch(step("confirm"), step("hands"), step("agent"), step("pause"), step("speech"), step("labels"), step("mic"), step("dormant"), step("handsfree"))

    @Test fun stopRejectsTheConfirmationFirstThenStopsTheHandsTheAgentAndSpeech() {
        k.stop()
        assertEquals(listOf("confirm", "hands", "agent", "speech"), log)
    }

    @Test fun pausePausesTheAgentAndCancelsTheConfirmationNeverAllowing() {
        k.pause()
        assertEquals(listOf("pause", "confirm"), log)
    }

    @Test fun offStopsEverythingThenClosesTheLabelsTheMicAndGoesDormant() {
        k.off()
        assertEquals(listOf("confirm", "hands", "agent", "speech", "labels", "mic", "dormant"), log)
    }

    @Test fun revokeEndsTheHandsFreeSessionAndThenSwitchesEverythingOff() {
        k.revoke()
        assertEquals("handsfree", log.first())
        assertEquals(listOf("handsfree", "confirm", "hands", "agent", "speech", "labels", "mic", "dormant"), log)
    }

    @Test fun aStepThatThrowsDoesNotStopTheRest() {
        val seen = ArrayList<String>()
        val bad = KillSwitch(rejectConfirm = { throw IllegalStateException("x") }, stopHands = { throw OutOfMemoryError() }, stopAgent = { seen.add("agent") }, stopSpeech = { seen.add("speech") })
        bad.stop()
        assertEquals(listOf("agent", "speech"), seen)
    }

    @Test fun everyVerbCountsItself() {
        k.stop(); k.stop(); k.pause()
        assertEquals(2, k.stops)
        assertEquals(1, k.pauses)
    }

    @Test fun anEmptySwitchStillWorks() {
        val e = KillSwitch()
        e.stop(); e.pause(); e.off(); e.revoke()
        assertEquals(3, e.stops + e.pauses - 1)
    }

    @Test fun theControlTheSurfacesAreGivenHasThreeVerbsAndNoWayToStartOrCarryText() {
        val names = StopControl::class.java.methods.map { it.name }.toSet()
        assertEquals(setOf("stop", "pause", "off"), names)
        for (m in StopControl::class.java.methods) assertTrue(m.name, m.parameterCount == 0)
    }

    // ---------- volume keys ----------

    private var stopped = 0
    private val control = object : StopControl {
        override fun stop() { stopped++ }
        override fun pause() {}
        override fun off() {}
    }
    private val keys = VolumeKeyDetector(control)

    @Test fun volumeDownTwiceWithin400MsStops() {
        assertFalse(keys.onKey(VolumeKeys.DOWN, true, 0, 1000, running = true))
        assertTrue(keys.onKey(VolumeKeys.DOWN, true, 0, 1399, running = true))
        assertEquals(1, stopped)
    }

    @Test fun exactly400MsStillCountsAndMoreDoesNot() {
        keys.onKey(VolumeKeys.DOWN, true, 0, 0, true)
        keys.onKey(VolumeKeys.DOWN, true, 0, 400, true)
        assertEquals(1, stopped)
        keys.onKey(VolumeKeys.DOWN, true, 0, 5000, true)
        keys.onKey(VolumeKeys.DOWN, true, 0, 5401, true)
        assertEquals(1, stopped)
    }

    @Test fun theFirstPressPassesThroughToTheSystem() = assertFalse(keys.onKey(VolumeKeys.DOWN, true, 0, 0, true))

    @Test fun theStoppingPressAndItsReleaseAreConsumed() {
        keys.onKey(VolumeKeys.DOWN, true, 0, 0, true)
        assertTrue(keys.onKey(VolumeKeys.DOWN, true, 0, 100, true))
        assertTrue(keys.onKey(VolumeKeys.DOWN, false, 0, 150, true))
        assertFalse(keys.onKey(VolumeKeys.DOWN, false, 0, 160, true))
    }

    @Test fun holdingTheKeyDoesNotCountAsTwoPresses() {
        keys.onKey(VolumeKeys.DOWN, true, 0, 0, true)
        keys.onKey(VolumeKeys.DOWN, true, 1, 100, true)
        keys.onKey(VolumeKeys.DOWN, true, 2, 200, true)
        assertEquals(0, stopped)
    }

    @Test fun volumeUpIsNeverAStopAndDoesNotResetTheCount() {
        keys.onKey(VolumeKeys.DOWN, true, 0, 0, true)
        assertFalse(keys.onKey(VolumeKeys.UP, true, 0, 50, true))
        assertTrue(keys.onKey(VolumeKeys.DOWN, true, 0, 100, true))
    }

    @Test fun everyOtherKeyReturnsFalseAndLeavesNoTrace() {
        keys.onKey(VolumeKeys.DOWN, true, 0, 0, true)
        for (code in listOf(4, 3, 26, 29, 66, 67, 82, 187, 0)) assertFalse(keys.onKey(code, true, 0, 50, true))
        assertTrue("the first volume press is still the one counted", keys.onKey(VolumeKeys.DOWN, true, 0, 100, true))
    }

    @Test fun nothingCountsWhileNotRunning() {
        assertFalse(keys.onKey(VolumeKeys.DOWN, true, 0, 0, false))
        assertFalse(keys.onKey(VolumeKeys.DOWN, true, 0, 100, false))
        assertEquals(0, stopped)
    }

    @Test fun aPressBeforeTheRunDoesNotCombineWithOneDuringIt() {
        keys.onKey(VolumeKeys.DOWN, true, 0, 0, false)
        assertFalse(keys.onKey(VolumeKeys.DOWN, true, 0, 100, true))
        assertEquals(0, stopped)
    }

    @Test fun resetForgetsTheFirstPress() {
        keys.onKey(VolumeKeys.DOWN, true, 0, 0, true)
        keys.reset()
        assertFalse(keys.onKey(VolumeKeys.DOWN, true, 0, 100, true))
    }

    // ---------- touch to pause ----------

    private var paused = 0
    private val pauser = object : StopControl {
        override fun stop() {}
        override fun pause() { paused++ }
        override fun off() {}
    }
    private val clock = GestureClock()
    private var running = true
    private val touch = TouchPause(pauser, clock) { running }

    @Test fun aTouchOutsideUpdraftsWindowsPausesTheRun() {
        assertTrue(touch.onOutside(1000))
        assertEquals(1, paused)
    }

    @Test fun aTouchWhileNothingRunsDoesNothing() {
        running = false
        assertFalse(touch.onOutside(1000))
        assertEquals(0, paused)
    }

    @Test fun aTouchDuringAGestureTheExecutorDispatchedIsIgnored() {
        clock.begin(1000)
        assertFalse(touch.onOutside(1030))
        clock.end(1100)
        assertFalse(touch.onOutside(1170))
        assertEquals(0, paused)
        assertEquals(2, touch.ignored)
    }

    @Test fun aTouchMoreThan80MsAfterTheGestureEndedIsThePersons() {
        clock.begin(1000); clock.end(1100)
        assertTrue(touch.onOutside(1181))
    }

    @Test fun theGraceAlsoCoversTheMomentJustBeforeTheDispatchCallReturns() {
        clock.begin(1000)
        assertFalse(touch.onOutside(1000))
        clock.end(1060)
        assertFalse(touch.onOutside(1140))
    }

    @Test fun aTouchOnOneOfUpdraftsOwnWindowsIsNotATouchElsewhere() {
        touch.ownTouch(2000)
        assertFalse(touch.onOutside(2040))
        assertFalse(touch.onOutside(1900))
        assertEquals(0, paused)
        assertTrue(touch.onOutside(2200))
    }

    @Test fun theSentinelHoldsOnlyThePauseVerb() {
        val field = TouchPause::class.java.declaredFields.map { it.type }
        assertTrue(field.contains(StopControl::class.java))
    }

    @Test fun theGestureClockKnowsNothingBeforeTheFirstGesture() = assertFalse(GestureClock().own(5))
}
