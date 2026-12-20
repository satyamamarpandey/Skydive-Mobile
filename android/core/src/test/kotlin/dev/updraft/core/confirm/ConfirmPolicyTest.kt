package dev.updraft.core.confirm

import dev.updraft.core.confirm.PillFx.confirm
import dev.updraft.core.gate.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 6.3 and 6.4: who may answer by voice, and what a hands-free session answers itself. */
class ConfirmPolicyTest {
    @Test fun voiceMayAnswerSendCallDeleteCameraMicrophoneEnterAndPlainAsks() {
        for (v in listOf(
            confirm("label:send", cap = "send"), confirm("label:call", cap = "call"), confirm("word:delete", cap = "delete"), confirm("label:camera", cap = "camera"),
            confirm("label:microphone", cap = "microphone"), confirm("enter:send", cap = "send"), confirm("ask-level"), confirm("hidden-target"), confirm("nameless-control"),
        )) assertTrue(v.reason, ConfirmPolicy.voiceAllowed(v))
    }

    @Test fun voiceNeverAnswersPayCredentialsSensitiveAppsCredentialScreensOrCrossAppText() {
        for (v in listOf(
            confirm("label:pay", cap = "pay"), confirm("word:pay", cap = "pay"), confirm("enter:pay", cap = "pay"), confirm("credentials"), confirm("label:credentials"),
            confirm("sensitive-app"), confirm("credential-screen"), confirm("cross-app-text"), confirm("secure-field"), confirm("label:send", "sensitive-app", cap = "send"),
        )) assertFalse(v.reason, ConfirmPolicy.voiceAllowed(v))
    }

    @Test fun voiceNeverAnswersWhatIsNotAConfirmation() {
        assertFalse(ConfirmPolicy.voiceAllowed(Verdict.Run()))
        assertFalse(ConfirmPolicy.voiceAllowed(Verdict.Refuse("no", "perm:app")))
    }

    @Test fun oneTouchOnlyReasonAmongOthersMakesItTouchOnly() = assertFalse(ConfirmPolicy.voiceAllowed(confirm("ask-level", "mixed-script", "cross-app-text")))

    @Test fun handsFreeAnswersTheFiveCapabilitiesEnterAndTheEveryActionAsk() {
        for (cap in listOf("send", "call", "delete", "camera", "microphone")) {
            assertTrue(cap, ConfirmPolicy.handsFreeMayAnswer(confirm("label:$cap", cap = cap)))
            assertTrue(cap, ConfirmPolicy.handsFreeMayAnswer(confirm("word:$cap", cap = cap)))
            assertTrue(cap, ConfirmPolicy.handsFreeMayAnswer(confirm("enter:$cap", cap = cap)))
        }
        assertTrue(ConfirmPolicy.handsFreeMayAnswer(confirm("ask-level")))
        assertTrue(ConfirmPolicy.handsFreeMayAnswer(confirm("label:send", "ask-level", cap = "send")))
        assertTrue(ConfirmPolicy.handsFreeMayAnswer(confirm("linebreak", "enter:send", cap = "send")))
    }

    @Test fun handsFreeNeverAnswersPayCredentialsSensitiveAppsCredentialScreensOrCrossAppText() {
        for (v in listOf(
            confirm("label:pay", cap = "pay"), confirm("credentials"), confirm("sensitive-app"), confirm("credential-screen"), confirm("cross-app-text"), confirm("secure-field"),
            confirm("label:send", "cross-app-text", cap = "send"), confirm("label:send", "sensitive-app", cap = "send"), confirm("ask-level", "sensitive-app"),
        )) assertFalse(v.reason, ConfirmPolicy.handsFreeMayAnswer(v))
    }

    @Test fun handsFreeStillAsksForNamelessHiddenMixedUnlabelledLowFidelityAndUnsureApp() {
        for (code in listOf("nameless-control", "hidden-target", "mixed-script", "unlabelled", "low-fidelity", "uncertain-app")) {
            assertFalse(code, ConfirmPolicy.handsFreeMayAnswer(confirm(code)))
            assertFalse(code, ConfirmPolicy.handsFreeMayAnswer(confirm("label:send", code, cap = "send")))
        }
    }

    @Test fun handsFreeAsksForACodeItHasNeverHeardOf() = assertFalse(ConfirmPolicy.handsFreeMayAnswer(confirm("brand-new-reason")))

    @Test fun handsFreeAsksForACapabilityOutsideItsList() {
        assertFalse(ConfirmPolicy.handsFreeMayAnswer(confirm("word:settings", cap = "settings")))
        assertFalse(ConfirmPolicy.handsFreeMayAnswer(confirm("label:send", cap = "settings")))
    }

    @Test fun aConfirmationWithNoReasonAtAllAsks() = assertFalse(ConfirmPolicy.handsFreeMayAnswer(confirm()))

    @Test fun aBareLineBreakThatNamesNoCapabilityAsks() = assertFalse(ConfirmPolicy.handsFreeMayAnswer(confirm("linebreak")))

    @Test fun handsFreeNeverAnswersWhatIsNotAConfirmation() {
        assertFalse(ConfirmPolicy.handsFreeMayAnswer(Verdict.Run()))
        assertFalse(ConfirmPolicy.handsFreeMayAnswer(Verdict.Refuse("no", "perm:app")))
    }

    @Test fun theHandsFreeCapabilitiesAreExactlyTheFiveOfSpec63() = assertEquals(setOf("send", "call", "delete", "camera", "microphone"), ConfirmPolicy.HANDS_FREE_CAPS)

    @Test fun everyTouchOnlyVerdictIsRefusedByHandsFreeAndByVoice() {
        for (code in dev.updraft.core.act.DeviceReasons.TOUCH_ONLY) {
            val v = confirm(code, "label:send", cap = "send")
            assertFalse(code, ConfirmPolicy.handsFreeMayAnswer(v))
            assertFalse(code, ConfirmPolicy.voiceAllowed(v))
        }
    }
}
