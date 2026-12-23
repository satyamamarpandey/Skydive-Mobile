package dev.updraft.android.journey

import dev.updraft.core.gate.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The first day in the `full` flavor: it starts in Dry-run and says so; the person's own commands act once they choose to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
class FirstUseJourneyTest : FirstUseJourneyBase() {
    override val freshMode = Mode.DRY_RUN
    override fun unknownRequestAnswer(r: JourneyRig): String = r.t("n.run.noProvider")

    @Test fun theModesKeepTheirOwnNamesAndDryRunIsTheDefault() {
        val r = JourneyRig()
        assertEquals(listOf(Mode.DRY_RUN, Mode.DRIVE, Mode.GUIDE), r.controller.availableModes)
        assertEquals("Drive", r.controller.modeLabel(Mode.DRIVE))
        assertEquals(Mode.DRY_RUN, r.controller.settings.mode)
    }

    @Test fun someoneWhoJustTapsStartKeepsDryRunAndIsToldPlainlyThatNothingWillBeTapped() {
        val r = JourneyRig("messenger-chat")
        onboardUpToApps(r)
        allowChatAndFinish(r, Mode.DRY_RUN)
        r.connectService()
        r.awaitWorld()
        r.type("scroll down")
        assertEquals(emptyList<String>(), r.log())
        assertTrue(r.controller.answer, r.controller.answer.contains("only a rehearsal"))
        assertTrue(r.controller.dryRunNotice)
    }

    @Test fun aModelThePersonSetUpMayPlanAndActInDriveThroughTheSameGates() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        r.provider(JourneyRig.CountingModel("press back\ndone \"went back\"\n"))
        r.type("get me out of this chat")
        assertEquals(listOf(back.toString()), r.log())
    }
}
