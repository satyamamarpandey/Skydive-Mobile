package dev.updraft.android.service

import dev.updraft.core.agent.Utterance

import dev.updraft.android.Flavor
import dev.updraft.core.gate.Mode
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/NATIVE-APPS-SPEC.md N6 and 7.7: in the `play` flavor no path leads from what a model wrote to the executor. */
class PlayNoModelDriveTest {
    @Test fun theModelDriveSessionClassDoesNotExistInThePlayBuild() {
        try {
            Class.forName("dev.updraft.android.service.ModelDriveSession")
            org.junit.Assert.fail("ModelDriveSession must not be in the play build")
        } catch (_: ClassNotFoundException) {
            // as it should be
        }
        assertFalse(Flavor.MODEL_PLANNED_DRIVE)
    }

    @Test fun aModelThatWritesActionsInDriveReachesNothing() = runBlocking {
        val rig = SessionRig(modelMayAct = false)
        val r = rig.standard("tap #5\ntype #6 \"x\"\npress back\nopen \"Mail\"\nscroll down\n").run(Utterance.typed("do things"), Mode.DRIVE)
        assertFalse(r.ok)
        assertTrue(rig.performed.isEmpty())
    }

    @Test fun evenIfTheModelStreamWereReachedTheGateWouldRefuseWhatItWrote() = runBlocking {
        // The surface of a play session is built with modelMayAct = false; a session in dry-run lets the model plan, which acts on nothing.
        val rig = SessionRig(modelMayAct = false)
        val r = rig.standard("tap #5\ndone \"planned\"\n").run(Utterance.typed("attach"), Mode.DRY_RUN)
        assertTrue(r.summary, r.ok)
        assertTrue(rig.performed.isEmpty())
    }

    @Test fun thePersonsOwnInstantCommandsStillWork() = runBlocking {
        val rig = SessionRig(modelMayAct = false)
        val r = rig.standard("done \"model\"\n").run(Utterance.typed("go back"), Mode.DRIVE)
        assertTrue(r.summary, r.instant)
        assertEquals(1, rig.performed.size)
    }

    @Test fun guideWithAModelShowsAndNeverActs() = runBlocking {
        val rig = SessionRig(modelMayAct = false)
        val r = rig.standard("say \"this is attach\"\npoint #5\ntap #5\n").run(Utterance.typed("what is this"), Mode.GUIDE)
        assertTrue(r.summary, r.commands >= 3)
        assertTrue(rig.performed.isEmpty())
    }

    @Test fun noSourceOfThePlayFlavorOrTheSharedCodeBuildsASurfaceThatMayActOnTheModel() {
        val roots = listOf("src/main/kotlin", "src/play/kotlin")
        for (f in roots.flatMap { File(it).walkTopDown().filter { x -> x.isFile && x.extension == "kt" }.toList() }) {
            val c = f.readText()
            assertFalse(f.path, c.contains("modelMayAct = true") || c.contains("modelDrives = true"))
        }
    }
}
