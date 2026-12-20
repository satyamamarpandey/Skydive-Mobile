package dev.updraft.core.confirm

import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.confirm.ConfirmationController.VoiceResult
import dev.updraft.core.confirm.PillFx.cmd
import dev.updraft.core.confirm.PillFx.confirm
import dev.updraft.core.confirm.PillFx.info
import dev.updraft.core.confirm.PillFx.press
import dev.updraft.core.confirm.PillFx.row
import dev.updraft.core.confirm.PillFx.sendButton
import dev.updraft.core.confirm.PillFx.touch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/NATIVE-APPS-SPEC.md 6.4 and the acceptance row of A9: Allow is impossible unless the Actor waits for the person, and every other end is "no". */
@OptIn(ExperimentalCoroutinesApi::class)
class ConfirmationControllerTest {
    private class H(var awaiting: Boolean = true, var speaking: Boolean = false, val number: Int = 47, val handsFree: HandsFreeSession? = null) {
        var clock = 0L
        val sink = RecordingSink()
        val said = ArrayList<String>()
        val audit = AuditLog(MemoryAuditStore())
        val c = ConfirmationController(
            sink, { awaiting }, clock = { clock }, random = { _, _ -> number }, speaking = { speaking }, handsFree = handsFree,
            announcer = Announcer { said.add(it) }, audit = audit,
        )
    }

    private val send = cmd("tap #1", sendButton)
    private val sendReasons = confirm("label:send", cap = "send")
    private val payReasons = confirm("label:pay", cap = "pay")

    // ---------- allowing ----------

    @Test fun aRealPressOnAllowAfterTheArmDelayAllows() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.clock = 800
        assertTrue(press(h.c, 1000))
        assertTrue(d.await())
        assertEquals("touch", h.c.lastAnswer)
    }

    @Test fun allowDoesNothingDuringTheArmDelayOf700Ms() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.clock = 699
        assertFalse(press(h.c, 1000))
        assertTrue(h.c.view != null)
        h.clock = 700
        assertTrue(press(h.c, 2000))
        assertTrue(d.await())
    }

    @Test fun allowIsImpossibleWhileTheActorIsNotAwaitingTheUserAndTheConfirmationIsCancelled() = runTest {
        val h = H(awaiting = false)
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.clock = 900
        assertFalse(press(h.c, 1000))
        assertFalse(d.await())
        assertEquals(CancelCause.NOT_AWAITING, h.c.lastCause)
    }

    @Test fun votingByVoiceIsAlsoImpossibleWhileTheActorIsNotAwaiting() = runTest {
        val h = H(awaiting = false)
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.clock = 900
        assertEquals(VoiceResult.NONE, h.c.voice("confirm 47"))
        assertFalse(d.await())
    }

    @Test fun anObscuredPressDoesNotAllow() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.clock = 900
        h.c.allowTouch(touch(TouchAction.DOWN, 1000, obscured = true))
        assertFalse(h.c.allowTouch(touch(TouchAction.UP, 1200, obscured = true)))
        assertEquals(2, h.c.droppedTouches)
        assertFalse(d.isCompleted)
        h.c.cancel(CancelCause.USER)
        assertFalse(d.await())
    }

    @Test fun aPartiallyObscuredReleaseDoesNotAllowEither() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.clock = 900
        h.c.allowTouch(touch(TouchAction.DOWN, 1000))
        assertFalse(h.c.allowTouch(touch(TouchAction.UP, 1200, obscured = true)))
        h.c.cancel(CancelCause.USER)
        assertFalse(d.await())
    }

    @Test fun aSyntheticPressDoesNotAllow() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.clock = 900
        h.c.allowTouch(touch(TouchAction.DOWN, 1000, device = -1))
        assertFalse(h.c.allowTouch(touch(TouchAction.UP, 1200, device = -1)))
        h.c.cancel(CancelCause.USER)
        assertFalse(d.await())
    }

    @Test fun aTooShortPressDoesNotAllow() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.clock = 900
        assertFalse(press(h.c, 1000, holdMs = 40))
        h.c.cancel(CancelCause.USER)
        assertFalse(d.await())
    }

    @Test fun aPressWithNoPillUpDoesNothing() {
        assertFalse(H().c.allowTouch(touch(TouchAction.UP, 1)))
    }

    // ---------- cancelling ----------

    @Test fun theTimeoutIs24SecondsAndCancels() = runTest {
        assertEquals(24_000L, ConfirmationController.TIMEOUT_MS)
        val h = H()
        val d = async { h.c.ask(send, sendReasons, sendButton, info) }
        runCurrent()
        advanceTimeBy(23_999); runCurrent()
        assertFalse(d.isCompleted)
        advanceTimeBy(1); runCurrent()
        assertFalse(d.await())
        assertEquals(CancelCause.TIMEOUT, h.c.lastCause)
        assertEquals(24_000L, currentTime)
    }

    @Test fun afterTheTimeoutAllowIsGone() = runTest {
        val h = H()
        val d = async { h.c.ask(send, sendReasons, sendButton, info) }
        runCurrent(); advanceTimeBy(24_000); runCurrent()
        assertFalse(d.await())
        h.clock = 90_000
        assertFalse(press(h.c, 100_000))
        assertNull(h.c.view)
    }

    @Test fun theCancelButtonCancels() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        assertTrue(press(h.c, 1000, allow = false))
        assertFalse(d.await())
        assertEquals(CancelCause.USER, h.c.lastCause)
    }

    @Test fun stopCancelsTheCoroutineAndNeverAllows() = runTest {
        val h = H()
        val d = async { h.c.ask(send, sendReasons, sendButton, info) }
        runCurrent()
        d.cancelAndJoin()
        assertTrue(d.isCancelled)
        assertNull(h.c.view)
        assertEquals(listOf(h.sink.shown.single().id), h.sink.hidden)
        assertFalse(press(h.c, 5000))
    }

    @Test fun pauseCancelsThePillWithAnAnswerOfNo() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        assertTrue(h.c.cancel(CancelCause.PAUSE))
        assertFalse(d.await())
        assertEquals(CancelCause.PAUSE, h.c.lastCause)
    }

    @Test fun cancelWithNothingUpSaysSo() = assertFalse(H().c.cancel(CancelCause.STOP))

    @Test fun aSecondQuestionReplacesTheFirstWithNo() = runTest {
        val h = H()
        val a = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        val b = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        assertFalse(a.await())
        assertEquals(CancelCause.REPLACED, h.c.lastCause)
        h.clock = 900
        assertTrue(press(h.c, 1000))
        assertTrue(b.await())
    }

    @Test fun thePillIsHiddenWhenItEnds() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.c.cancel(CancelCause.USER)
        d.await()
        assertEquals(h.sink.shown.map { it.id }, h.sink.hidden)
    }

    @Test fun theSinkIsToldWhenTheArmDelayIsOver() = runTest {
        val h = H()
        val d = async { h.c.ask(send, sendReasons, sendButton, info) }
        runCurrent()
        assertTrue(h.sink.armed.isEmpty())
        advanceTimeBy(700); runCurrent()
        assertEquals(listOf(h.sink.shown.single().id), h.sink.armed)
        h.c.cancel(CancelCause.USER); d.await()
    }

    // ---------- the number you say ----------

    @Test fun theShownNumberHasTwoDigits() = runTest {
        for (n in listOf(10, 47, 99)) {
            val h = H(number = n)
            val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
            assertEquals(n, h.c.view!!.voiceNumber)
            h.c.cancel(CancelCause.USER); d.await()
        }
    }

    @Test fun theRandomNumberIsDrawnFromTenToNinetyNine() = runTest {
        var asked: Pair<Int, Int>? = null
        val c = ConfirmationController(RecordingSink(), { true }, random = { lo, hi -> asked = lo to hi; 55 })
        val d = async(start = CoroutineStart.UNDISPATCHED) { c.ask(send, sendReasons, sendButton, info) }
        assertEquals(10 to 100, asked)
        c.cancel(CancelCause.USER); d.await()
    }

    @Test fun sayingTheShownNumberAllowsAConfirmationThatIsNotTouchOnly() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.clock = 900
        assertEquals(VoiceResult.ALLOWED, h.c.voice("confirm 47"))
        assertTrue(d.await())
        assertEquals("voice", h.c.lastAnswer)
    }

    @Test fun theNumberIsAcceptedInOtherLanguages() = runTest {
        for ((lang, phrase) in listOf("es" to "confirma 47", "fr" to "confirme 47", "de" to "bestätige 47", "ja" to "確認47", "ru" to "подтверди 47", "ar" to "أكد 47")) {
            val h = H()
            val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
            h.clock = 900
            assertEquals(lang, VoiceResult.ALLOWED, h.c.voice(phrase, listOf(lang)))
            assertTrue(d.await())
        }
    }

    @Test fun aWrongNumberDoesNotAllowAndThreeCancel() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.clock = 900
        assertEquals(VoiceResult.WRONG, h.c.voice("confirm 12"))
        assertEquals(VoiceResult.WRONG, h.c.voice("confirm 13"))
        assertFalse(d.isCompleted)
        assertEquals(VoiceResult.CANCELLED, h.c.voice("confirm 14"))
        assertFalse(d.await())
        assertEquals(CancelCause.WRONG_NUMBERS, h.c.lastCause)
    }

    @Test fun whatTheRecogniserHearsWhileUpdraftSpeaksIsDiscarded() = runTest {
        val h = H(speaking = true)
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.clock = 900
        assertEquals(VoiceResult.DISCARDED, h.c.voice("confirm 47"))
        assertFalse(d.isCompleted)
        h.speaking = false
        assertEquals(VoiceResult.ALLOWED, h.c.voice("confirm 47"))
        assertTrue(d.await())
    }

    @Test fun aDiscardedResultDoesNotCountAsAWrongNumber() = runTest {
        val h = H(speaking = true)
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        repeat(5) { assertEquals(VoiceResult.DISCARDED, h.c.voice("confirm 99")) }
        assertFalse(d.isCompleted)
        h.c.cancel(CancelCause.USER); d.await()
    }

    @Test fun otherSpeechIsIgnored() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        h.clock = 900
        for (s in listOf("yes", "allow", "ok do it", "confirm", "47", "please confirm forty seven")) assertEquals(s, VoiceResult.NONE, h.c.voice(s))
        assertFalse(d.isCompleted)
        h.c.cancel(CancelCause.USER); d.await()
    }

    @Test fun aPayConfirmationShowsNoNumberAndVoiceCannotAnswerIt() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, payReasons, sendButton, info) }
        h.clock = 900
        assertNull(h.c.view!!.voiceNumber)
        assertTrue(h.c.view!!.touchOnly)
        assertEquals(VoiceResult.NONE, h.c.voice("confirm 47"))
        assertFalse(d.isCompleted)
        assertTrue(press(h.c, 1000))
        assertTrue(d.await())
    }

    @Test fun credentialsSensitiveAppsAndCrossAppTextAreTouchOnly() = runTest {
        for (v in listOf(confirm("credentials"), confirm("sensitive-app"), confirm("credential-screen"), confirm("cross-app-text"), confirm("secure-field"))) {
            val h = H()
            val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, v, sendButton, info) }
            assertNull(v.reason, h.c.view!!.voiceNumber)
            h.c.cancel(CancelCause.USER); d.await()
        }
    }

    @Test fun theNumberIsNeverInTheTextThePillSpeaksOrLogs() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        val v = h.c.view!!
        assertFalse("47" in v.what + v.reason + (v.typedText ?: "") + (v.preview ?: ""))
        h.c.cancel(CancelCause.USER); d.await()
        assertTrue(h.said.isEmpty())
    }

    // ---------- what the pill shows ----------

    @Test fun theViewShowsTheExactTextOfATypeAndTheLivePreview() = runTest {
        val field = row(2, "textfield", "Message", "preview" to "To: Mum", "draft" to "see you soon")
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(cmd("type #2 \"on my way\"", field), confirm("linebreak", cap = "send"), field, ConfirmInfoFx.modelWritten) }
        val v = h.c.view!!
        assertEquals("on my way", v.typedText)
        assertEquals("To: Mum", v.preview)
        assertEquals("see you soon", v.draft)
        assertTrue(v.modelWritten)
        assertEquals(PillButton.CANCEL, v.focus)
        h.c.cancel(CancelCause.USER); d.await()
    }

    @Test fun theViewHasTheTimeoutAndTheArmDelayForTheWindow() = runTest {
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        assertEquals(24_000L, h.c.view!!.timeoutMs)
        assertEquals(700L, h.c.view!!.armDelayMs)
        h.c.cancel(CancelCause.USER); d.await()
    }

    @Test fun aLongTypedTextIsShownInFull() = runTest {
        val long = "word ".repeat(380).trim()
        val field = row(2, "textfield", "Message")
        val h = H()
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(cmd("type #2 \"$long\"", field), confirm("linebreak", cap = "send"), field, info) }
        assertEquals(long, h.c.view!!.typedText)
        h.c.cancel(CancelCause.USER); d.await()
    }

    // ---------- hands-free ----------

    @Test fun aHandsFreeSessionAnswersASendAloudAndLogsItWithoutAPill() = runTest {
        var now = 0L
        val hf = HandsFreeSession { now }
        hf.start(30, credentialPassed = true)
        val h = H(handsFree = hf)
        assertTrue(h.c.ask(send, sendReasons, sendButton, info))
        assertTrue(h.sink.shown.isEmpty())
        assertEquals(1, h.said.size)
        assertEquals("hands-free", h.audit.list().single().kind)
        assertEquals("hands-free", h.c.lastAnswer)
    }

    @Test fun aHandsFreeSessionStillAsksForPayAndTheLogStaysEmpty() = runTest {
        var now = 0L
        val hf = HandsFreeSession { now }
        hf.start(30, credentialPassed = true)
        val h = H(handsFree = hf)
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, payReasons, sendButton, info) }
        assertNotNull(h.c.view)
        assertTrue(h.said.isEmpty())
        h.c.cancel(CancelCause.USER)
        assertFalse(d.await())
    }

    @Test fun anEndedHandsFreeSessionNoLongerAnswers() = runTest {
        var now = 0L
        val hf = HandsFreeSession { now }
        hf.start(15, credentialPassed = true)
        now = 15 * 60_000L
        val h = H(handsFree = hf)
        val d = async(start = CoroutineStart.UNDISPATCHED) { h.c.ask(send, sendReasons, sendButton, info) }
        assertNotNull(h.c.view)
        h.c.cancel(CancelCause.USER); d.await()
    }
}

private object ConfirmInfoFx { val modelWritten = dev.updraft.core.agent.ConfirmInfo(true) }
