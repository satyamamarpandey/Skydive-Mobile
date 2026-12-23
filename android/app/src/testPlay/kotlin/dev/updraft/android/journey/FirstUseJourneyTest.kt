package dev.updraft.android.journey

import dev.updraft.core.gate.Mode
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The first day in the `play` flavor: what the person says acts; what a model writes never does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
class FirstUseJourneyTest : FirstUseJourneyBase() {
    override val freshMode = Mode.DRIVE
    override fun unknownRequestAnswer(r: JourneyRig): String = r.t("n.run.cantDoPlay")

    @Test fun theModesAreOfferedWithTheActingOneFirstAndNamedForWhatItDoes() {
        val r = JourneyRig()
        assertEquals(listOf(Mode.DRIVE, Mode.DRY_RUN, Mode.GUIDE), r.controller.availableModes)
        assertEquals("Do what I say", r.controller.modeLabel(Mode.DRIVE))
        assertTrue(r.controller.modeDetail(Mode.DRIVE), r.controller.modeDetail(Mode.DRIVE).contains("The AI never acts"))
        assertEquals("Dry-run", r.controller.modeLabel(Mode.DRY_RUN))
        assertEquals("Guide", r.controller.modeLabel(Mode.GUIDE))
    }

    @Test fun aNewInstallActsOnTheFirstCommandWithoutChoosingAnyMode() {
        val r = JourneyRig("messenger-chat")
        ready(r, mode = freshMode) // the mode question is answered with what is already selected
        assertEquals(Mode.DRIVE, r.controller.settings.mode)
        r.type("scroll down")
        assertTrue(r.log().toString(), r.log().any { it.startsWith("SCROLL_DOWN on") })
    }

    @Test fun anInstallFromBeforeTheFixMovesToTheActingModeOnceAndALaterDryRunIsKept() {
        val r = JourneyRig(storedSettings = """{"schema":1,"onboarded":true,"mode":"dry-run","disclosureVersion":1}""")
        assertEquals("the old default is moved to the acting mode", Mode.DRIVE, r.controller.settings.mode)
        assertEquals(Mode.DRIVE, r.container.settings().mode)
        val onDisk = File(r.app.filesDir, "settings.json").readText()
        assertTrue(onDisk, onDisk.contains("\"mode\":\"drive\"") && onDisk.contains("\"modeRev\":1"))

        r.controller.setMode(Mode.DRY_RUN)
        assertEquals("a deliberate choice of Dry-run", Mode.DRY_RUN, r.container.settings().mode)
        val again = r.reopen()
        assertEquals("is kept when the app is opened again", Mode.DRY_RUN, again.settings.mode)
        assertEquals(Mode.DRY_RUN, r.container.settings().mode)
    }

    @Test fun anInstallThatNeverChoseAnythingKeepsMovingNoFurtherThanTheOneStep() {
        val r = JourneyRig(storedSettings = """{"schema":1,"onboarded":true,"mode":"guide"}""")
        assertEquals("Guide was a choice", Mode.GUIDE, r.controller.settings.mode)
    }

    @Test fun whatAModelWritesCanNotActInAnyModeOfThisFlavor() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        val model = JourneyRig.CountingModel("press back\ntap #1\ntype #6 \"hello\"\ndone \"all done\"\n")
        r.provider(model)

        // "Do what I say": the model is not even asked.
        r.type("tidy up my chat")
        assertEquals(0, model.asked)
        assertEquals(emptyList<String>(), r.log())
        assertEquals(r.t("n.run.cantDoPlay"), r.controller.answer)

        // Guide: the model is asked and every acting line it writes is refused.
        r.controller.setMode(Mode.GUIDE)
        r.type("tidy up my chat")
        assertTrue(model.asked > 0)
        assertEquals(emptyList<String>(), r.log())

        // Dry-run: planned, shown as a rehearsal, never done.
        val askedBefore = model.asked
        r.controller.setMode(Mode.DRY_RUN)
        r.type("tidy up my chat")
        assertTrue(model.asked > askedBefore)
        assertEquals(emptyList<String>(), r.log())
        assertEquals("a model's plan is never promised to happen after a change of mode", r.t("n.run.rehearsalPlan"), r.controller.answer)
        assertFalse(r.controller.answer, r.controller.answer.contains("switch to"))
        assertFalse("never called Drive here", r.controller.modeLabel(Mode.DRIVE) == "Drive")
    }

    @Test fun aPlanAModelWroteInDryRunCanNotBeSavedReplayedOrCarriedIntoTheActingMode() {
        val r = JourneyRig("messenger-chat")
        ready(r, mode = Mode.DRY_RUN)
        r.grantMicrophone()
        val model = JourneyRig.CountingModel("press back\ntap #1\ntype #6 \"hello\"\nopen \"Mail\"\ndone \"all done\"\n")
        r.provider(model)
        r.type("tidy up my chat")
        assertTrue("the model planned", model.asked > 0)
        assertEquals(emptyList<String>(), r.log())

        // The plan is not something that was done: there is nothing to save, so no workflow can replay it as the person's own script.
        r.say("save what I just did as Tidy")
        assertEquals(r.t("n.wf.nothingToSave"), r.controller.answer)
        assertTrue(r.container.workflows.list().isEmpty())
        assertEquals(null, r.container.host?.lastRun())

        // The acting mode: the same words, a follow-up and a spoken yes reach no model and nothing on the phone.
        r.controller.setMode(Mode.DRIVE)
        val asked = model.asked
        r.type("tidy up my chat")
        r.type("carry out that plan")
        r.say("yes, carry out the plan you made")
        r.say("run Tidy")
        assertEquals("the model is not asked in the acting mode, whatever was planned before", asked, model.asked)
        assertEquals(emptyList<String>(), r.log())
        assertEquals(r.t("n.run.cantDoPlay"), r.controller.answer)

        // And the person's own word still acts, right after all that.
        r.type("go back")
        assertEquals(listOf(dev.updraft.core.act.Acted.Global(dev.updraft.core.act.GlobalAction.BACK).toString()), r.log())
    }

    @Test fun aModelWritingWhileThePersonsOwnCommandRunsAddsNothingToIt() {
        val r = JourneyRig("messenger-chat")
        ready(r)
        val model = JourneyRig.CountingModel("tap #1\npress home\ndone \"more\"\n")
        r.provider(model)
        r.type("scroll down")
        assertEquals("exactly the one thing the person asked for", 1, r.log().size)
        assertTrue(r.log().single().startsWith("SCROLL_DOWN on"))
        assertEquals(0, model.asked)
    }
}
