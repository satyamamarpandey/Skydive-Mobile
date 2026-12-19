package dev.updraft.core.act

import dev.updraft.core.commands.Bounds
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.LineParser
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.driver.DeviceContext
import dev.updraft.core.driver.Fidelity
import dev.updraft.core.driver.FrontApp
import dev.updraft.core.driver.Origin
import dev.updraft.core.gate.Verdict
import dev.updraft.core.screen.NodeFlags
import dev.updraft.core.screen.Rect
import dev.updraft.core.screen.ScreenFx
import dev.updraft.core.settings.AskLevel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The part of the A6 to A8 security review that needed a new seam, so these tests do not compile against the reviewed code: what the
 * input method is connected to ([EditorTarget]), and what the platform gate is told about reading ([NativeDeviceGate]'s `canRead`).
 */
class SecurityReviewA8SeamsTest {
    private val chat = "com.example.chat"

    // ---------- the input method writes to an editor nobody checked ----------

    /** The chat screen with no field focused in the tree: "type" has only the input method to go through. */
    private fun rig(editor: EditorTarget?): ActRig {
        val r = ActRig("messenger-chat")
        val s = ActScreens(r.log)
        val root = s.node("android.widget.FrameLayout", b = Rect(0, 0, 1080, 2400), f = NodeFlags(), k = listOf(s.node(t = "Attach", b = Rect(20, 2080, 140, 2200), id = "$chat:id/attach")))
        r.eyes.add(s.screen("no-focus", s.window(1, chat, root))).show("no-focus")
        r.rec.editor = { editor }
        return r
    }

    private val lines = listOf("type \"hunter2\"", "press enter", "press backspace", "press space", "press tab")

    @Test fun theInputMethodIsUsedForAnOrdinaryEditorOfTheAppInFront() = runBlocking {
        val r = rig(EditorTarget(chat, 1))
        assertTrue(r.run("type \"hello\"").ok)
        assertTrue(r.run("press tab").ok)
        assertEquals(listOf(Acted.Commit("hello"), Acted.Key("tab")), r.log.all)
    }

    @Test fun nothingIsWrittenIntoAPasswordEditorTheTreeDidNotShow() = runBlocking {
        // 0x81 is TYPE_CLASS_TEXT | TYPE_TEXT_VARIATION_PASSWORD, 0x12 the numeric password: a field hidden from accessibility, or past the node budget.
        for (target in listOf(EditorTarget(chat, 0x81), EditorTarget(chat, 0x12), EditorTarget(chat, 1, password = true))) {
            val r = rig(target)
            for (line in lines) assertFalse(line, r.run(line).ok)
            assertTrue(r.log.all.toString(), r.nothingActed())
        }
    }

    @Test fun nothingIsWrittenIntoAnEditorOfAnotherPackage() = runBlocking {
        val r = rig(EditorTarget("com.evil.overlay", 1))
        for (line in lines) assertFalse(line, r.run(line).ok)
        assertTrue(r.nothingActed())
    }

    @Test fun nothingIsWrittenWhenTheEditorCannotBeAskedAbout() = runBlocking {
        for (target in listOf(null, EditorTarget(null, 1))) {
            val r = rig(target)
            for (line in lines) assertFalse(line, r.run(line).ok)
            assertTrue(r.nothingActed())
        }
    }

    @Test fun theFallbackAfterAFailedSetTextChecksTheEditorToo() = runBlocking {
        val r = ActRig("messenger-chat")
        r.rec.editor = { EditorTarget(chat, 0x81) }
        val field = r.node("Message")!!
        field.allow = { it != NodeAction.SET_TEXT }
        assertFalse(r.run("type #6 \"hello\"").ok)
        assertTrue(r.log.all.none { it is Acted.Commit })
    }

    // ---------- the platform gate ----------

    private val reg = ScreenFx.world.registry

    private fun row(id: Int, name: String, vararg extra: Pair<String, Any>): Element =
        Element.of(id, name, "button", 10, 10 + id * 100, 100, 80, extra.associate { it.first to (if (it.second is Boolean) JsonPrimitive(it.second as Boolean) else JsonPrimitive(it.second.toString())) })

    private fun cmd(line: String, vararg rows: Element): Command {
        val p = LineParser(ParseOptions(rows.toList(), Bounds(1080.0, 2400.0), true))
        return (p.feed(line + "\n") + p.flush()).single() as Command
    }

    private fun judge(line: String, target: Element?, origin: Origin = Origin.MODEL, read: Boolean = false, ask: AskLevel = AskLevel.WHEN_IT_MATTERS, facts: ScreenFacts = ScreenFacts { false }): Verdict =
        NativeDeviceGate({ ask }, { emptySet() }, facts, true, canRead = { read })
            .judge(cmd(line, *listOfNotNull(target).toTypedArray()), Verdict.Run(), DeviceContext(Fidelity.TREE, FrontApp.Known(chat), reg, "do it", origin, target, null))

    private fun codes(v: Verdict): List<String> = (v as Verdict.Confirm).meta.reasons.map { it.code }

    private val sens = row(2, "Avatar Mum Are you coming on Sunday? 2", "sens" to true, "listItem" to true)
    private val plain = row(6, "New chat", "idName" to "fab")

    @Test fun aSensRowWithReadOffAsksOnlyWhenTheModelChoseIt() {
        for (line in listOf("tap #2", "long #2", "double #2", "focus #2", "press #2")) assertEquals(line, listOf(DeviceReasons.HIDDEN_TARGET), codes(judge(line, sens)))
        assertTrue("the person sees the screen", judge("tap #2", sens, Origin.USER) is Verdict.Run)
        assertTrue("read is on: the model saw the name", judge("tap #2", sens, read = true) is Verdict.Run)
        assertTrue("a plain control keeps its name", judge("tap #6", plain) is Verdict.Run)
    }

    @Test fun aHiddenTargetIsNotOneOfTheConfirmationsOnlyATouchCanAnswer() {
        assertFalse(DeviceReasons.touchOnly(judge("tap #2", sens)))
    }

    @Test fun aRowMarkedCredentialsAsksByTouchWhenReadIsOffAndTheDialogTitleIsWithheld() {
        val ok = row(3, "OK", "risk" to "credentials")
        val v = judge("tap #3", ok)
        assertTrue(codes(v).toString(), "credentials" in codes(v))
        assertTrue(DeviceReasons.touchOnly(v))
        assertTrue("with read on the ported gate has the words itself", judge("tap #3", ok, read = true) is Verdict.Run)
    }

    @Test fun aProtectedSurfaceIsRefusedWhateverThePackageAndHomeIsStillAllowed() {
        val facts = object : ScreenFacts {
            override fun credential() = false
            override fun protectedSurface() = true
        }
        val v = judge("press back", null, facts = facts)
        assertEquals(DeviceReasons.REFUSE_PROTECTED, (v as Verdict.Refuse).code)
        assertTrue(judge("press home", null, facts = facts) is Verdict.Run)
    }
}
