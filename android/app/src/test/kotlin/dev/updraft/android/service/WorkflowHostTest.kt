package dev.updraft.android.service

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.UpdraftAccessibilityService
import dev.updraft.android.UpdraftApplication
import dev.updraft.core.agent.Utterance
import dev.updraft.core.settings.Settings
import dev.updraft.core.settings.SettingsSanitizer
import dev.updraft.core.workflow.WorkflowInput
import dev.updraft.core.workflow.WorkflowResult
import dev.updraft.core.workflow.WorkflowStart
import dev.updraft.core.workflow.WorkflowStep
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A13 on the real service host: workflows start from the person's voice or a tap and nothing else, and the memory is forgotten on the listed events. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkflowHostTest {
    private val container get() = (ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication).container

    private fun agree() {
        File(ApplicationProvider.getApplicationContext<UpdraftApplication>().filesDir, "settings.json")
            .writeText(SettingsSanitizer.encode(Settings().copy(disclosureVersion = dev.updraft.android.model.DISCLOSURE_VERSION), null)!!)
    }

    private fun awaitWorld() {
        val until = System.nanoTime() + 5_000_000_000L
        while (container.worldFeed.world == null && System.nanoTime() < until) Thread.sleep(5)
        assertNotNull(container.worldFeed.world)
    }

    private fun connected(): org.robolectric.android.controller.ServiceController<UpdraftAccessibilityService> {
        agree()
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        awaitWorld()
        return c
    }

    private fun awaitIdle(host: HostLink) {
        val until = System.nanoTime() + 8_000_000_000L
        Thread.sleep(50)
        while (host.running() && System.nanoTime() < until) Thread.sleep(5)
        assertFalse(host.running())
    }

    private fun starts(): List<String> = container.auditLog.list().filter { it.code == "workflow:start" }.map { it.desc }

    @Test fun aSpokenRunOfAWorkflowByItsNameStartsItAndATypedOneDoesNot() {
        val c = connected()
        container.workflows.add("Go home", emptyList(), listOf(WorkflowStep("home", "press home")))
        val host = container.host!!
        assertTrue(host.start(Utterance.typed("run go home")))
        awaitIdle(host)
        assertEquals("a typed sentence is an ordinary task, never a workflow", emptyList<String>(), starts())
        assertTrue(host.start(Utterance.spoken("run go home")))
        awaitIdle(host)
        assertEquals(listOf("Workflow started (voice)"), starts())
        c.destroy()
    }

    @Test fun aTapStartsAWorkflowAndSaysSoInTheAudit() {
        val c = connected()
        val w = (container.workflows.add("Go home", emptyList(), listOf(WorkflowStep("home", "press home"))) as WorkflowResult.Ok).value
        val host = container.host!!
        assertTrue(host.startWorkflow(WorkflowStart.touched(w), dryRun = false))
        awaitIdle(host)
        assertEquals(listOf("Workflow started (touch)"), starts())
        c.destroy()
    }

    @Test fun aWorkflowWithInputsOrAnImportedOneIsNotStartedByVoiceAndTheAnswerSaysWhy() {
        val c = connected()
        container.workflows.add("Greet", listOf(WorkflowInput("who", "Who")), listOf(WorkflowStep("home", "type \"hi {{who}}\"")))
        container.workflows.importFile("{\"v\":1,\"name\":\"From a friend\",\"createdAt\":1,\"platform\":\"android\",\"inputs\":[],\"steps\":[{\"app\":\"home\",\"line\":\"press home\"}]}")
        val said = CopyOnWriteArrayList<String>()
        container.runEvents.add(object : RunListener { override fun answer(text: String) { said.add(text) } })
        val host = container.host!!
        assertTrue(host.start(Utterance.spoken("run greet")))
        assertTrue(host.start(Utterance.spoken("run from a friend")))
        assertEquals(2, said.size)
        assertTrue(said[0], said[0].contains("has inputs"))
        assertTrue(said[1], said[1].contains("was imported"))
        assertEquals(emptyList<String>(), starts())
        c.destroy()
    }

    @Test fun noWorkflowStartsBeforeTheDisclosureWasAgreedTo() {
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        c.get().onServiceConnected()
        val w = (container.workflows.add("Go home", emptyList(), listOf(WorkflowStep("home", "press home"))) as WorkflowResult.Ok).value
        assertFalse(container.host!!.startWorkflow(WorkflowStart.touched(w), false))
        assertFalse(container.host!!.start(Utterance.spoken("run go home")))
        c.destroy()
    }

    @Test fun saveWhatIJustDidByVoiceSaysThereIsNothingWhenNothingRanAndStoresNothing() {
        val c = connected()
        val said = CopyOnWriteArrayList<String>()
        container.runEvents.add(object : RunListener { override fun answer(text: String) { said.add(text) } })
        assertTrue(container.host!!.start(Utterance.spoken("save what I just did as tea time")))
        assertEquals(1, said.size)
        assertTrue(said[0], said[0].contains("nothing to save"))
        assertEquals(0, container.workflows.list().size)
        c.destroy()
    }

    @Test fun theKillSwitchStopForgetsTheFollowUpMemory() {
        val c = connected()
        container.followUp.record("open the chat", "opened", emptyList())
        assertEquals(1, container.followUp.size)
        UpdraftAccessibilityService.controls!!.stop()
        assertEquals(0, container.followUp.size)
        container.followUp.record("again", "x", emptyList())
        UpdraftAccessibilityService.controls!!.pause()
        assertEquals("a pause is not a stop", 1, container.followUp.size)
        UpdraftAccessibilityService.controls!!.kill.revoke()
        assertEquals(0, container.followUp.size)
        c.destroy()
    }

    @Test fun theShellsStopRevokeAndProviderChangeForgetEvenWithoutAConnectedService() {
        val env = container.env()
        container.followUp.record("a", "b", emptyList()); env.stopRun()
        assertEquals(0, container.followUp.size)
        container.followUp.record("a", "b", emptyList()); env.revokeAll()
        assertEquals(0, container.followUp.size)
        container.followUp.record("a", "b", emptyList()); env.forgetFollowUp()
        assertEquals(0, container.followUp.size)
    }

    @Test fun theHostWatchesTheScreenAndForgetsWhenItLocksOrSleeps() {
        val c = connected()
        val km = ApplicationProvider.getApplicationContext<Application>().getSystemService(android.app.KeyguardManager::class.java)
        org.robolectric.Shadows.shadowOf(km).setKeyguardLocked(false)
        container.followUp.record("a", "b", emptyList())
        Thread.sleep(1_400)
        assertEquals("an awake, unlocked phone keeps it", 1, container.followUp.size)
        org.robolectric.Shadows.shadowOf(km).setKeyguardLocked(true)
        val until = System.nanoTime() + 4_000_000_000L
        while (container.followUp.size > 0 && System.nanoTime() < until) Thread.sleep(20)
        assertEquals("the lock ended it", 0, container.followUp.size)
        c.destroy()
    }
}
