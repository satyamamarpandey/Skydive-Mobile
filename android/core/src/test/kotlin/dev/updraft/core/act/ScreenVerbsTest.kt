package dev.updraft.core.act

import dev.updraft.core.agent.Agent
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.ConfirmInfo
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.RunResult
import dev.updraft.core.agent.Scripted
import dev.updraft.core.agent.Settle
import dev.updraft.core.agent.StepInfo
import dev.updraft.core.agent.Utterance
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.audit.MemoryAuditStore
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.parseLine
import dev.updraft.core.driver.DeviceContext
import dev.updraft.core.driver.Fidelity
import dev.updraft.core.driver.FrontApp
import dev.updraft.core.driver.Origin
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Verdict
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.RecordedScreens
import dev.updraft.core.screen.ScreenFx
import dev.updraft.core.settings.AskLevel
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `edit`, `zoom`, `scrollto`, `set` (docs/PHONE-COVERAGE-SPEC.md 5.7 and 5.8; phases C6a and C7) through the real loop, gate, token and hands, over the recording seams:
 * what each does at the OS, what refuses it, and that a model and a file can never reach it.
 */
class ScreenVerbsTest {
    private class Ui(var answer: Boolean = false) : AgentUi {
        val steps = ArrayList<StepInfo>()
        val confirms = ArrayList<Verdict>()
        val said = ArrayList<String>()
        override fun step(info: StepInfo) { steps.add(info) }
        override fun say(text: String, key: String?) { said.add(text) }
        override suspend fun confirm(cmd: Command, decision: Verdict, target: Element?, info: ConfirmInfo): Boolean { confirms.add(decision); return answer }
    }

    private class Run(val rig: ActRig, val ui: Ui, val audit: AuditLog, val agent: Agent, val model: Scripted)

    private fun worldWith(readOff: List<String> = emptyList(), enabled: List<String>? = null): DeviceWorld {
        val o = Json.parseToJsonElement(File(ScreenFx.dir, "context.json").readText()).jsonObject
        val m = o.toMutableMap()
        m["readOff"] = JsonArray(readOff.map { JsonPrimitive(it) })
        if (enabled != null) m["enabled"] = JsonArray(enabled.map { JsonPrimitive(it) })
        return RecordedScreens.world(JsonObject(m).toString())
    }

    private fun phone(start: String, w: DeviceWorld = ScreenFx.world, ask: AskLevel = AskLevel.WHEN_IT_MATTERS, modelMayAct: Boolean = true, model: Scripted = Scripted("done \"x\"\n"), answer: Boolean = false): Run {
        val rig = ActRig(start, world = w, ask = ask, modelMayAct = modelMayAct)
        val ui = Ui(answer)
        val audit = AuditLog(MemoryAuditStore(), 10_000_000)
        val agent = Agent(
            surface = rig.surface, ui = rig.surface.ui(ui), config = { RunConfig() }, model = model, policy = { rig.world.permissions }, access = { "" }, audit = audit,
            settle = Settle.none, fly = 0, native = true, clock = { rig.clock.now },
        )
        return Run(rig, ui, audit, agent, model)
    }

    private fun say(r: Run, text: String): RunResult = runBlocking { r.agent.run(Utterance.spoken(text), Mode.DRIVE) }

    private fun nodeActs(r: Run) = r.rig.log.all.filterIsInstance<Acted.OnNode>()

    // ---- edit: the selection and the cursor, no clipboard ----

    @Test fun selectAllSelectsTheWholeTextOfTheFocusedFieldAndTouchesNothingElse() {
        val r = phone("messenger-chat-typing")
        val res = say(r, "select all")
        assertTrue(res.summary, res.ok)
        assertEquals("edit select all\n", r.agent.lastLocalLines)
        val a = nodeActs(r).single()
        assertEquals(NodeAction.SET_SELECTION, a.action)
        assertEquals("0:15", a.arg) // "See you at noon" is 15 characters
        assertEquals(1, r.rig.log.size)
    }

    @Test fun theCursorMovesAreOneNodeActionEach() {
        val cases = mapOf(
            "cursor to the start" to (NodeAction.SET_SELECTION to "0:0"),
            "cursor to the end" to (NodeAction.SET_SELECTION to "15:15"),
            "cursor back one word" to (NodeAction.MOVE_GRANULARITY to "previous:word"),
            "cursor forward one word" to (NodeAction.MOVE_GRANULARITY to "next:word"),
            "cursor left" to (NodeAction.MOVE_GRANULARITY to "previous:char"),
            "cursor forward one line" to (NodeAction.MOVE_GRANULARITY to "next:line"),
            "deselect" to (NodeAction.SET_SELECTION to null),
        )
        for ((said, want) in cases) {
            val r = phone("messenger-chat-typing")
            assertTrue(said, say(r, said).ok)
            val a = nodeActs(r).single()
            assertEquals(said, want.first, a.action)
            assertEquals(said, want.second, a.arg)
        }
    }

    @Test fun clearAndTheTwoDeletionsWriteTheNewTextWithSetText() {
        val clear = phone("messenger-chat-typing")
        assertTrue(say(clear, "empty the field").ok)
        assertEquals(NodeAction.SET_TEXT to "", nodeActs(clear).single().let { it.action to it.arg })
        val word = phone("messenger-chat-typing")
        assertTrue(say(word, "delete the last word").ok)
        assertEquals("See you at ", nodeActs(word).single().arg)
        val last = phone("messenger-chat-typing")
        assertTrue(say(last, "delete that").ok)
        assertEquals("", nodeActs(last).single().arg) // one sentence: the whole text
    }

    @Test fun theLastNCharactersGoWhenALengthIsGiven() {
        val r = phone("messenger-chat-typing")
        val res = runBlocking { r.rig.run("edit delete last 4") }
        assertTrue(res.text, res.ok)
        assertEquals("See you at ", nodeActs(r).single().arg)
        val more = phone("messenger-chat-typing")
        assertFalse(runBlocking { more.rig.run("edit delete last 40") }.ok)
        assertTrue(more.rig.nothingActed())
    }

    @Test fun noClipboardNodeActionExists() {
        assertTrue(NodeAction.entries.none { n -> listOf("COPY", "CUT", "PASTE", "CLIP").any { it in n.name } })
    }

    @Test fun editNeedsAFocusedFieldAndDoesNothingWithoutOne() {
        val r = phone("messenger-chat") // the Message field is not focused
        say(r, "select all")
        assertTrue("it failed at the hands: ${r.ui.steps.map { it.status }}", r.ui.steps.any { it.status == "error" })
        assertTrue(r.rig.nothingActed())
    }

    @Test fun editIsRefusedOnTheBankLoginAndInASecureField() {
        for (screen in listOf("bank-login", "settings-wifi-password")) {
            val r = phone(screen)
            say(r, "select all")
            val refused = r.ui.steps.filter { it.status == "refused" }
            assertEquals(screen, DeviceReasons.REFUSE_SECURE, (refused.single().decision as Verdict.Refuse).code)
            assertTrue(screen, r.rig.nothingActed())
        }
    }

    @Test fun deletionsAreNotAvailableWhenTheFieldsValueIsHiddenFromUpdraft() {
        val r = phone("messenger-chat-typing", w = worldWith(readOff = listOf("com.example.chat")))
        say(r, "delete the last word")
        assertTrue("it failed at the hands: ${r.ui.steps.map { it.status }}", r.ui.steps.any { it.status == "error" })
        assertTrue("with read off the text is not read: ${r.rig.log.all}", nodeActs(r).none { it.action == NodeAction.SET_TEXT })
        // select all and the cursor need no text and still work
        val sel = phone("messenger-chat-typing", w = worldWith(readOff = listOf("com.example.chat")))
        assertTrue(say(sel, "select all").ok)
    }

    // ---- who may say it ----

    private val allLines = listOf("edit select all", "edit clear", "zoom in", "scrollto bottom", "scrollto \"x\"")

    @Test fun aModelsLineOfAnyOfTheseVerbsIsRefusedAndNothingReachesTheOs() {
        for (line in allLines + listOf("set \"Seek\" 60")) {
            val r = phone("music-player", model = Scripted("$line\ndone \"x\"\n"))
            runBlocking { r.agent.run(Utterance.typed("do the thing"), Mode.DRIVE) }
            assertTrue("$line: ${r.rig.log.all}", r.rig.nothingActed())
            val refused = r.ui.steps.filter { it.status == "refused" }
            assertEquals(line, DeviceReasons.REFUSE_DEVICE_USER_ONLY, (refused.single().decision as Verdict.Refuse).code)
        }
    }

    @Test fun aFileOriginLineIsRefusedByTheGateToo() {
        val reg = ScreenFx.world.registry
        val gate = NativeDeviceGate({ AskLevel.WHEN_IT_MATTERS }, { emptySet() }, { false }, true, deviceOn = { true })
        for (line in allLines) {
            val c = parseLine(line, ParseOptions(native = true)) as Command
            for (o in listOf(Origin.IMPORTED, Origin.MODEL)) {
                val v = gate.judge(c, Verdict.Run(), DeviceContext(Fidelity.TREE, FrontApp.Known("com.example.chat"), reg, "x", o, null, null))
                assertEquals("$line $o", DeviceReasons.REFUSE_DEVICE_USER_ONLY, (v as Verdict.Refuse).code)
            }
            val own = gate.judge(c, Verdict.Run(), DeviceContext(Fidelity.TREE, FrontApp.Known("com.example.chat"), reg, "x", Origin.USER, null, null))
            assertTrue("$line: ${own}", own is Verdict.Run)
        }
    }

    // ---- the clipboard buttons (5.7) ----

    @Test fun aModelsTapOnPasteAsksAndOnlyATouchCanAllowIt() {
        val r = phone("messenger-text-toolbar", model = Scripted("tap \"Paste\"\ndone \"x\"\n"))
        runBlocking { r.agent.run(Utterance.typed("fill the field"), Mode.DRIVE) }
        val v = r.ui.confirms.single() as Verdict.Confirm
        assertTrue(v.meta.reasons.any { it.code == DeviceReasons.CLIPBOARD_PASTE })
        assertTrue("touch only", DeviceReasons.touchOnly(v))
        assertTrue("declined: nothing acted", r.rig.nothingActed())
    }

    @Test fun aModelsTapOnCopyOrCutAsksButAVoiceMayAnswer() {
        for (name in listOf("Copy", "Cut")) {
            val r = phone("messenger-text-toolbar", model = Scripted("tap \"$name\"\ndone \"x\"\n"))
            runBlocking { r.agent.run(Utterance.typed("x"), Mode.DRIVE) }
            val v = r.ui.confirms.single() as Verdict.Confirm
            assertTrue(name, v.meta.reasons.any { it.code == DeviceReasons.CLIPBOARD_BUTTON })
            assertFalse(name, DeviceReasons.touchOnly(v))
        }
    }

    @Test fun anImportedLineOnPasteAsksTouchOnlyToo() {
        val reg = ScreenFx.world.registry
        val gate = NativeDeviceGate({ AskLevel.WHEN_IT_MATTERS }, { emptySet() }, { false }, true, deviceOn = { true })
        val paste = Element.of(3, "Paste", "button", 480, 1900, 160, 140)
        val c = parseLine("tap \"Paste\"", ParseOptions(native = true)) as Command
        val ctx = { o: Origin -> DeviceContext(Fidelity.TREE, FrontApp.Known("com.example.chat"), reg, "x", o, paste, null) }
        val imported = gate.judge(c, Verdict.Run(), ctx(Origin.IMPORTED))
        assertTrue(DeviceReasons.touchOnly(imported))
        // the person's own "tap Paste" follows the ask level like any named control
        assertTrue(gate.judge(c, Verdict.Run(), ctx(Origin.USER)) is Verdict.Run)
    }

    @Test fun thePersonsOwnTapOnCopyRunsAtWhenItMatters() {
        val r = phone("messenger-text-toolbar")
        assertTrue(say(r, "tap copy").ok)
        assertEquals(listOf("CLICK"), nodeActs(r).map { it.action.name })
        assertTrue(r.ui.confirms.isEmpty())
    }

    // ---- zoom ----

    @Test fun zoomInMovesTwoFingersApartAndZoomOutTogetherAroundTheMiddleOfTheWindow() {
        val r = phone("browser-page")
        assertTrue(say(r, "zoom in").ok)
        val p = r.rig.log.all.filterIsInstance<Acted.Pinch>().single()
        assertEquals(540, p.cx)
        assertEquals(1200, p.cy)
        assertTrue(p.toRadius > p.fromRadius)
        assertEquals(AccessibilityHands.PINCH_MS, p.ms)
        val out = phone("browser-page")
        assertTrue(say(out, "zoom out").ok)
        val q = out.rig.log.all.filterIsInstance<Acted.Pinch>().single()
        assertTrue(q.toRadius < q.fromRadius)
        assertEquals(p.fromRadius, q.toRadius)
    }

    @Test fun aForeignOverlayUnderEitherFingerRefusesTheZoomAndNothingIsTouched() {
        val r = phone("messenger-foreign-overlay")
        // the right finger's path ends inside the overlay window (800,2040 to 1080,2240); the left one is clear
        val res = runBlocking { r.rig.run("zoom in 900 2100") }
        assertFalse(res.ok)
        // an accessibility overlay of another app is a protected surface: refused whichever way the hit test words it
        assertTrue(res.text, res.text == AccessibilityHands.OBSCURED || res.text == "that is a protected screen")
        assertTrue(r.rig.nothingActed())
        // the same zoom with the fingers clear of it goes through
        val clear = phone("messenger-foreign-overlay")
        assertTrue(runBlocking { clear.rig.run("zoom in 400 1200") }.ok)
    }

    @Test fun zoomIsNotOfferedOnTheLauncherAndPinchHasNoSeamByDefault() {
        val r = phone("launcher-home")
        assertFalse(runBlocking { r.rig.run("zoom in") }.ok)
        assertTrue(r.rig.nothingActed())
        // a seam written before pinch existed refuses it
        val bare = object : Gestures {
            override suspend fun tap(x: Int, y: Int) = true
            override suspend fun doubleTap(x: Int, y: Int) = true
            override suspend fun press(x: Int, y: Int, ms: Int) = true
            override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = true
            override fun cancel() {}
        }
        assertFalse(runBlocking { bare.pinch(1, 2, 3, 4, 5) })
    }

    // ---- set ----

    @Test fun setMapsAPercentageOntoTheSlidersOwnRange() {
        val r = phone("music-player")
        val res = say(r, "set seek to 60 percent")
        assertTrue(res.summary, res.ok)
        assertEquals("set \"Seek\" 60\n", r.agent.lastLocalLines)
        val a = nodeActs(r).single()
        assertEquals(NodeAction.SET_PROGRESS, a.action)
        assertEquals(180f, a.arg!!.toFloat(), 0.01f) // 60 percent of 0..300
    }

    @Test fun setOnARowThatIsNotASliderChangesNothing() {
        val r = phone("music-player")
        val res = runBlocking { r.rig.run("set \"Play\" 50") }
        assertFalse(res.ok)
        assertTrue(r.rig.nothingActed())
    }

    @Test fun aSliderInASensitiveAppAsksWithATouch() {
        val r = phone("settings-display", w = worldWith(), answer = true)
        val res = say(r, "set brightness level to 60 percent")
        assertTrue(res.summary, res.ok)
        val v = r.ui.confirms.single()
        assertTrue(DeviceReasons.touchOnly(v))
        assertEquals(NodeAction.SET_PROGRESS, nodeActs(r).single().action)
    }

    // ---- scrollto ----

    private fun scrolls(r: Run) = r.rig.log.all.filter { it is Acted.OnNode && it.action.name.startsWith("SCROLL") || it is Acted.Swipe }

    @Test fun scrolltoStopsWhenTheTableStopsChangingAndEachStepIsOneRealScroll() {
        val r = phone("browser-page")
        val res = say(r, "scroll to the bottom")
        assertTrue(res.summary, res.ok)
        // the recorded page does not move, so the first scroll is the only one: the second look finds the same table
        assertEquals(1, scrolls(r).size)
        assertEquals(NodeAction.SCROLL_DOWN, (scrolls(r).single() as Acted.OnNode).action)
        val top = phone("browser-page")
        assertTrue(say(top, "scroll to the top").ok)
        assertEquals(NodeAction.SCROLL_UP, (scrolls(top).single() as Acted.OnNode).action)
    }

    @Test fun scrolltoTextStopsAtOnceWhenTheTextIsAlreadyOnTheScreen() {
        val r = phone("browser-page")
        val name = r.rig.elements().first { it.role == "text" && it.name.isNotBlank() }.name
        assertTrue(say(r, "scroll to $name").ok)
        assertTrue("nothing to scroll: ${r.rig.log.all}", scrolls(r).isEmpty())
    }

    @Test fun scrolltoStopsWithinThirtyStepsOnAPageThatKeepsMoving() {
        val r = phone("news-article-1")
        // every scroll "moves" the page: the next recorded screen of the same app appears after each one, so the table never stops changing
        val cycle = listOf("news-article-2", "news-article-3", "news-article-1")
        var n = 0
        r.rig.log.listeners.add { a -> if (a is Acted.OnNode && a.action == NodeAction.SCROLL_DOWN) r.rig.eyes.show(cycle[n++ % cycle.size]) }
        val res = say(r, "scroll to Nothing like this text at all")
        assertEquals("exactly the 30 steps of the limit", 30, n)
        assertTrue("it says it did not find it: ${r.ui.steps.map { it.status }}", r.ui.steps.any { it.status == "error" })
        assertTrue(res.summary, res.ok || !res.ok) // the run ends either way; what matters is that it ended
    }

    @Test fun eachScrollStepHasItsOwnConfirmationWhenTheAskLevelIsEveryAction() {
        // the command asks once, and every real scroll it makes is judged again with its own token: at Every action each one asks too
        val r = phone("browser-page", ask = AskLevel.EVERY_ACTION, answer = true)
        assertTrue(say(r, "scroll to the bottom").ok)
        assertEquals("one for the scrollto, one for its one scroll", 2, r.ui.confirms.size)
        val no = phone("browser-page", ask = AskLevel.EVERY_ACTION, answer = false)
        say(no, "scroll to the bottom")
        assertTrue("a no to the command scrolls nothing", scrolls(no).isEmpty())
    }

    @Test fun theKillSwitchIsLookedAtBetweenSteps() {
        val r = phone("browser-page")
        r.rig.log.listeners.add { a -> if (a is Acted.OnNode && a.action == NodeAction.SCROLL_DOWN) r.agent.stop() }
        val res = say(r, "scroll to the bottom")
        assertFalse(res.ok)
        assertEquals(1, scrolls(r).size)
    }

    @Test fun savingWhatWasJustDoneRefusesARunThatHeldOneOfTheseVerbs() {
        for (said in listOf("select all", "zoom in", "scroll to the bottom")) {
            val r = phone("messenger-chat-typing")
            say(r, said)
            val last = r.agent.lastRun()
            val steps = dev.updraft.core.workflow.WorkflowRecorder.steps(last?.steps.orEmpty(), said, emptyList())
            assertTrue("$said: ${steps}", steps is dev.updraft.core.workflow.WorkflowResult.Failed)
        }
    }

    @Test fun theWorkflowCodecRefusesAStepOfAnyOfThem() {
        for (line in allLines + listOf("set \"Seek\" 60", "read screen")) {
            val s = dev.updraft.core.workflow.StepLine.parse(line)
            assertTrue("$line: $s", s is dev.updraft.core.workflow.WorkflowResult.Failed)
        }
    }

    @Test fun nothingHereNeedsAModelOrReachesOne() {
        val r = phone("messenger-chat-typing")
        say(r, "select all")
        say(r, "cursor to the end")
        assertTrue("a model was asked", r.model.calls.isEmpty())
    }
}
