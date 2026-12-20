package dev.updraft.android.service

import dev.updraft.core.agent.Utterance

import dev.updraft.android.Flavor
import dev.updraft.core.act.Acted
import dev.updraft.core.act.NodeAction
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.Settle
import dev.updraft.core.gate.Mode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `full` flavor: `ModelDriveSession` lets a model-planned run act, through the same gates, token and hands. */
class FullModelDriveTest {
    private fun drive(rig: SessionRig, reply: String) = ModelDriveSession.create(rig.surface, object : AgentUi {}, { RunConfig() }, rig.model(reply), { rig.world.permissions }, null, Settle.none)

    @Test fun theClassExistsAndTheFlagIsOn() {
        assertTrue(Flavor.MODEL_PLANNED_DRIVE)
        assertEquals("dev.updraft.android.service.ModelDriveSession", ModelDriveSession::class.java.name)
    }

    @Test fun aModelPlannedTapReachesTheNodeThroughTheActor() = runBlocking {
        val rig = SessionRig(modelMayAct = true)
        val r = drive(rig, "tap #5\ndone \"ok\"\n").run(Utterance.typed("attach a file"))
        assertTrue(r.summary, r.ok)
        assertEquals(listOf(NodeAction.CLICK), rig.performed.filterIsInstance<Acted.OnNode>().map { it.action })
    }

    @Test fun aSessionBuiltTheStandardWayStillRefusesWhatTheModelWritesEvenInTheFullFlavor() = runBlocking {
        val rig = SessionRig(modelMayAct = false)
        val r = rig.standard("tap #5\n").run(Utterance.typed("attach"), Mode.DRIVE)
        assertFalse(r.ok)
        assertTrue(rig.performed.isEmpty())
    }

    @Test fun aModelPlannedRunIsStillGated() = runBlocking {
        val rig = SessionRig("bank-accounts", modelMayAct = true)
        val r = drive(rig, "tap #1\n").run(Utterance.typed("check the account"))
        assertFalse(r.ok) // nobody answered the confirmation: a sensitive app always asks
        assertTrue(rig.performed.isEmpty())
    }

    @Test fun stopStopsTheRun() = runBlocking {
        val rig = SessionRig(modelMayAct = true)
        val s = drive(rig, "tap #5\ndone \"ok\"\n")
        s.stop()
        assertEquals(1, rig.rec.cancelled)
    }
}
