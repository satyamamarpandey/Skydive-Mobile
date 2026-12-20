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
import dev.updraft.core.screen.ScreenFx
import dev.updraft.core.settings.AskLevel
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A workflow that came from a file acts like the person's own in every flavor, but the rules that distrust an author who is not the person apply to it
 * as they do to the model (docs/NATIVE-APPS-SPEC.md 4.11, 6.3). The `play` flavor still refuses what a model wrote.
 */
class ImportedOriginTest {
    private val reg = ScreenFx.world.registry
    private val chat = "com.example.chat"
    private val named = Element.of(5, "Attach", "button", 10, 10, 100, 80, mapOf("idName" to JsonPrimitive("attach")))
    private val nameless = Element.of(6, "", "button", 10, 10, 100, 80)
    private val hidden = Element.of(7, "", "button", 10, 10, 100, 80, mapOf("hidden" to JsonPrimitive(true), "idName" to JsonPrimitive("x")))

    private fun cmd(line: String, vararg rows: Element): Command {
        val p = LineParser(ParseOptions(rows.toList(), Bounds(1080.0, 2400.0), true))
        return (p.feed(line + "\n") + p.flush()).single() as Command
    }

    private fun judge(origin: Origin, line: String, target: Element, ask: AskLevel = AskLevel.WHEN_IT_MATTERS, modelMayAct: Boolean = true): Verdict =
        NativeDeviceGate({ ask }, { emptySet() }, { false }, modelMayAct).judge(cmd(line, target), Verdict.Run(), DeviceContext(Fidelity.TREE, FrontApp.Known(chat), reg, "do it", origin, target, null))

    @Test fun aNamelessControlAsksForAnImportedWorkflowAtEveryLevelButNotForThePersonsOwn() {
        for (level in AskLevel.entries) assertTrue(level.name, judge(Origin.IMPORTED, "tap #6", nameless, level) is Verdict.Confirm)
        assertTrue(judge(Origin.USER, "tap #6", nameless) is Verdict.Run)
    }

    @Test fun aControlWhoseNameTheModelMayNotReadAsksForAnImportedWorkflow() {
        val v = judge(Origin.IMPORTED, "tap #7", hidden)
        assertTrue(v is Verdict.Confirm && v.meta.reasons.any { it.code == DeviceReasons.HIDDEN_TARGET })
        assertTrue(judge(Origin.USER, "tap #7", hidden) !is Verdict.Confirm || (judge(Origin.USER, "tap #7", hidden) as Verdict.Confirm).meta.reasons.none { it.code == DeviceReasons.HIDDEN_TARGET })
    }

    @Test fun aNamedControlRunsForImportedAndOwnAlike() {
        assertTrue(judge(Origin.IMPORTED, "tap #5", named) is Verdict.Run)
        assertTrue(judge(Origin.USER, "tap #5", named) is Verdict.Run)
    }

    @Test fun theFlavorThatCannotLetAModelActStillActsForAWorkflowAndStillRefusesTheModel() {
        assertTrue(judge(Origin.USER, "tap #5", named, modelMayAct = false) is Verdict.Run)
        assertTrue(judge(Origin.IMPORTED, "tap #5", named, modelMayAct = false) is Verdict.Run)
        val m = judge(Origin.MODEL, "tap #5", named, modelMayAct = false)
        assertTrue(m is Verdict.Refuse)
        assertEquals(DeviceReasons.REFUSE_MODEL_DRIVE, (m as Verdict.Refuse).code)
    }

    @Test fun theThreeOriginsAreTheOnlyOnes() {
        assertEquals(setOf("USER", "MODEL", "IMPORTED"), Origin.entries.map { it.name }.toSet())
    }
}
