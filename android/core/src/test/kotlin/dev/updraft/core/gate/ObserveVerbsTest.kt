package dev.updraft.core.gate

import dev.updraft.core.commands.Command
import dev.updraft.core.commands.GUIDE_VERBS
import dev.updraft.core.commands.MUTATING
import dev.updraft.core.commands.NATIVE_VERBS
import dev.updraft.core.commands.OBSERVE_VERBS
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.Verb
import dev.updraft.core.commands.parseLine
import dev.updraft.core.gate.GateFixtures.allow
import dev.updraft.core.gate.GateFixtures.ctx
import dev.updraft.core.gate.GateFixtures.gate
import dev.updraft.core.gate.GateFixtures.policy
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The decision about the observe-only verbs `waitfor`, `expect` and `look` (A2's `OBSERVE_VERBS`): neither acting nor Guide
 * verbs. They run in Dry-run and Drive without a capability or a confirmation, Guide and a screenshot refuse them, and an
 * unreadable policy fails closed. See the KDoc of [SafetyGate].
 */
class ObserveVerbsTest {
    private val lines = listOf("waitfor \"Network\" 3000", "expect \"Network\"", "look")

    private fun parse(line: String): Command = parseLine(line, ParseOptions(native = true)) as? Command ?: error("not a command: $line")

    @Test fun theyAreNeitherActingNorGuideVerbs() {
        assertEquals(setOf(Verb.WAITFOR, Verb.EXPECT, Verb.LOOK), OBSERVE_VERBS)
        for (v in OBSERVE_VERBS) {
            assertFalse(v.word, v in MUTATING)
            assertFalse(v.word, v in GUIDE_VERBS)
        }
    }

    @Test fun inDriveTheyRunWithoutAnyCapabilityOrApp() {
        for (line in lines) {
            val v = gate.gate(parse(line), ctx("notes", policy.default()))
            assertEquals(line, Verdict.Run(), v)
        }
    }

    @Test fun inDryRunTheyRunToo() {
        // A plan that only observes has nothing to simulate: the observation is the point of the step.
        for (line in lines) assertEquals(line, Verdict.Run(), gate.gate(parse(line), ctx("notes", policy.default(), mode = Mode.DRY_RUN)))
    }

    @Test fun inGuideTheyAreRefusedByTheGuideRuleAndNotTerminal() {
        for (line in lines) {
            val r = gate.gate(parse(line), ctx("notes", policy.allowAll(), mode = Mode.GUIDE)) as Verdict.Refuse
            assertEquals(line, "mode:guide", r.code)
            assertFalse(line, r.terminal)
        }
    }

    @Test fun onAScreenshotTheyAreRefused() {
        for (line in lines) {
            val r = gate.gate(parse(line), ctx("notes", policy.allowAll(), surface = Surface.PHOTO)) as Verdict.Refuse
            assertEquals(line, "mode:photo", r.code)
        }
    }

    @Test fun withoutAReadablePolicyTheyFailClosedLikeActingVerbs() {
        for (line in lines) {
            val r = gate.gate(parse(line), ctx("notes", null)) as Verdict.Refuse
            assertEquals(line, "perm:policy", r.code)
            assertTrue(line, r.terminal)
        }
    }

    @Test fun lookingForRiskyWordsDoesNotAskBecauseNothingIsDone() {
        val p = allow("shop" to listOf(Cap.ACT))
        for (line in listOf("waitfor \"Delete everything\" 500", "expect \"Pay now\"")) {
            assertEquals(line, Verdict.Run(), gate.gate(parse(line), ctx("shop", p)))
        }
    }

    @Test fun everyNativeVerbFallsInExactlyOneOfTheFourClasses() {
        for (v in NATIVE_VERBS) {
            val classes = listOf(v in MUTATING, v in GUIDE_VERBS, v in OBSERVE_VERBS, v in dev.updraft.core.commands.READ_VERBS).count { it }
            assertTrue("${v.word} is in $classes classes", classes <= 1)
        }
        // The only verbs in no class are the ones the PWA already had: open is acting, so none is left out. `read` (phase C8) speaks the screen aloud and changes nothing.
        val unclassified = NATIVE_VERBS.filter { it !in MUTATING && it !in GUIDE_VERBS && it !in OBSERVE_VERBS && it !in dev.updraft.core.commands.READ_VERBS }
        assertEquals(emptyList<Verb>(), unclassified)
        assertEquals(setOf(Verb.READ), dev.updraft.core.commands.READ_VERBS)
    }

    @Test fun aVerbOutsideEveryClassWouldBeRefusedInGuide() {
        // The Guide rule is "refuse unless listed", so a verb added later cannot slip through until it is listed.
        val unknownToGuide = Verb.entries.filter { it !in GUIDE_VERBS }
        for (v in unknownToGuide) {
            val c = Command(v, dev.updraft.core.commands.CommandArgs(), v.word)
            val verdict = gate.gate(c, ctx("notes", policy.allowAll(), mode = Mode.GUIDE))
            assertTrue(v.word, verdict is Verdict.Refuse && verdict.code == "mode:guide")
        }
    }
}
