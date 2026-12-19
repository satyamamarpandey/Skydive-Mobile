package dev.updraft.core.gate

import dev.updraft.core.commands.Command
import dev.updraft.core.commands.CommandArgs
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.MUTATING
import dev.updraft.core.commands.ParseError
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.Verb
import dev.updraft.core.commands.parseLine
import dev.updraft.core.gate.GateFixtures.allow
import dev.updraft.core.gate.GateFixtures.cmd
import dev.updraft.core.gate.GateFixtures.codes
import dev.updraft.core.gate.GateFixtures.ctx
import dev.updraft.core.gate.GateFixtures.el
import dev.updraft.core.gate.GateFixtures.gate
import dev.updraft.core.gate.GateFixtures.policy
import dev.updraft.core.gate.GateFixtures.text
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.Surface
import java.util.Locale
import kotlin.random.Random
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of the gate that no E row names: parse errors, dry run, target derivation, fail-closed paths, word matching. */
class GateBehaviourTest {
    private val notes = allow("notes" to listOf(Cap.READ, Cap.ACT, Cap.DELETE))

    @Test fun noCommandIsAParseRefusal() {
        val r = gate.gate(null, GateContext()) as Verdict.Refuse
        assertEquals("parse", r.code)
        assertEquals("empty", r.reason)
        assertFalse(r.terminal)
    }

    @Test fun aParseErrorIsRefusedWithItsMessage() {
        val bad = parseLine("tap #99", ParseOptions(elements = emptyList()))
        assertTrue(bad is ParseError)
        val r = gate.gate(bad, ctx("notes", notes)) as Verdict.Refuse
        assertEquals("parse", r.code)
        assertEquals((bad as ParseError).error, r.reason)
    }

    @Test fun aMutatingVerbWithoutAPolicyIsRefusedAndTerminal() {
        val b = el(1, "OK", "button", "none")
        val r = gate.gate(cmd("tap #1", b), ctx("notes", null, target = b)) as Verdict.Refuse
        assertEquals("perm:policy", r.code)
        assertTrue(r.terminal)
    }

    @Test fun aNonActingVerbRunsEvenWithoutAPolicy() {
        assertEquals(Verdict.Run(), gate.gate(cmd("say \"hi\""), ctx("notes", null)))
    }

    @Test fun dryRunSimulatesAndSaysWhatItWouldAsk() {
        val plain = el(1, "Continue", "button", "none")
        val v = gate.gate(cmd("tap #1", plain), ctx("notes", notes, mode = Mode.DRY_RUN, target = plain))
        assertEquals("dry run", (v as Verdict.Simulate).reason)
        val del = el(2, "Remove", "button", "delete")
        val w = gate.gate(cmd("tap #2", del), ctx("notes", notes, mode = Mode.DRY_RUN, target = del)) as Verdict.Simulate
        assertEquals("would ask first: \"Remove\" deletes something", w.reason)
        assertEquals("delete", w.meta.cap)
    }

    @Test fun dryRunStillRefusesWhatIsNotPermitted() {
        val b = el(1, "OK", "button", "none")
        val r = gate.gate(cmd("tap #1", b), ctx("shop", notes, mode = Mode.DRY_RUN, target = b)) as Verdict.Refuse
        assertEquals("perm:app", r.code)
    }

    @Test fun theTargetIsTakenFromTheCommandWhenTheContextDoesNotSayAndFromElementAtForACoordinate() {
        val del = el(1, "Remove", "button", "delete")
        val viaElement = gate.gate(cmd("tap #1", del), ctx("notes", notes, target = null, given = false))
        assertTrue(viaElement.toString(), viaElement is Verdict.Confirm)
        val coord = cmd("tap 50 50")
        val c = GateContext(mode = Mode.DRIVE, policy = notes, app = "notes", surface = Surface.PHONE, elementAt = { _, _ -> del })
        assertTrue(gate.gate(coord, c) is Verdict.Confirm)
        // Told that there is no target, the gate does not look one up.
        val told = GateContext(mode = Mode.DRIVE, policy = notes, app = "notes", target = TargetRef.Given(null), surface = Surface.PHONE, elementAt = { _, _ -> del })
        assertTrue(gate.gate(coord, told) is Verdict.Run)
    }

    @Test fun fromTheHomeScreenNothingRiskyIsReachableButTheQuestionIsStillAsked() {
        val del = el(1, "Remove", "button", "delete")
        val c = gate.gate(cmd("tap #1", del), ctx("home", policy.default(), target = del)) as Verdict.Confirm
        assertNull(c.meta.cap)
        assertEquals("home", c.meta.app)
    }

    @Test fun reasonsAreJoinedInOrder() {
        val b = el(1, "Delete", "button")
        val c = gate.gate(cmd("tap #1", b), ctx("notes", notes, target = b)) as Verdict.Confirm
        assertEquals("\"Delete\" can delete (Delete); this control has no safety label", c.reason)
    }

    @Test fun everyPermissionRefusalIsTerminalAndTheOthersAreNot() {
        val b = el(1, "OK", "button", "none")
        val perm = gate.gate(cmd("tap #1", b), ctx("shop", notes, target = b)) as Verdict.Refuse
        assertTrue(perm.terminal)
        val mode = gate.gate(cmd("tap #1", b), ctx("notes", notes, mode = Mode.GUIDE, target = b)) as Verdict.Refuse
        assertFalse(mode.terminal)
    }

    @Test fun theVerdictJsonCarriesTheFieldsOfThePwa() {
        val b = el(1, "Remove", "button", "delete")
        val j = gate.gate(cmd("tap #1", b), ctx("notes", notes, target = b)).toJson()
        assertEquals(setOf("action", "reason", "code", "app", "cap", "risk", "reasons"), j.keys)
        assertEquals(JsonPrimitive("confirm"), j["action"])
        assertEquals(setOf("action", "reason", "code"), Verdict.Run().toJson().keys)
        val none = gate.gate(cmd("tap #1", el(1, "OK", "button", "none")), ctx("notes", notes, target = el(1, "OK", "button", "none"))).toJson()
        assertEquals(JsonPrimitive(""), none["risk"])
        assertTrue(none["cap"] is JsonPrimitive)
        assertEquals(JsonNull, none["cap"])
    }

    @Test fun theGateNeverChangesThePolicyItIsGiven() {
        val before = notes.toJson()
        val b = el(1, "Remove", "button", "delete")
        gate.gate(cmd("tap #1", b), ctx("notes", notes, target = b))
        assertEquals(before, notes.toJson())
    }

    // ---------- native additions ----------

    @Test fun aNameThatWasNotResolvedToAControlNeverRuns() {
        val p = notes
        for (line in listOf("tap \"Save\"", "long \"Save\"", "focus \"Save\"")) {
            val c = parseLine(line, ParseOptions(native = true)) as Command
            val r = gate.gate(c, ctx("notes", p, target = null)) as Verdict.Refuse
            assertEquals(line, "unresolved", r.code)
            assertFalse(line, r.terminal)
        }
    }

    @Test fun aResolvedNamedTargetIsJudgedLikeAnyOtherTarget() {
        val c = parseLine("tap \"Remove\"", ParseOptions(native = true)) as Command
        val del = el(1, "Remove", "button", "delete")
        assertTrue(gate.gate(c, ctx("notes", notes, target = del)) is Verdict.Confirm)
    }

    @Test fun globalActionsAreActingVerbsOfThePressFamily() {
        val c = parseLine("press recents", ParseOptions(native = true)) as Command
        assertTrue(c.verb in MUTATING)
        assertTrue(gate.gate(c, ctx("notes", notes)) is Verdict.Run)
        assertEquals("perm:app", (gate.gate(c, ctx("shop", notes)) as Verdict.Refuse).code)
    }

    // ---------- word matching ----------

    @Test fun classifyFindsTheCategoryInEveryShippedLanguageAndNullOtherwise() {
        assertEquals("send", classify("Send"))
        assertEquals("delete", classify("Eliminar"))
        assertEquals("pay", classify("Zahlen"))
        assertEquals("credentials", classify("Sign in"))
        assertEquals("call", classify("Call Ava"))
        assertNull(classify("Weather"))
        assertNull(classify(""))
        assertNull(classify(null))
        assertTrue(isRisky("S e n d"))
        assertFalse(isRisky("Plan the weekend"))
    }

    @Test fun classifySeesThroughWidthZeroWidthAndLookAlikeLetters() {
        assertEquals("send", classify("\uff33\uff25\uff2e\uff24")) // full-width SEND
        assertEquals("send", classify("Se\u200bnd"))
        assertEquals("pay", classify("P\u0430y")) // a Cyrillic a
    }

    @Test fun classifyIsNotChangedByATurkishDefaultLocale() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("delete", classify("DELETE"))
            assertEquals("delete", classify("S\u0130L"))
            assertEquals("delete", classify("SIL"))
            assertEquals("send", classify("SEND"))
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test fun aBackOutNameDoesNotNeedTheCapabilityButAMixedOneStillCounts() {
        val p = allow("shop" to listOf(Cap.ACT)) // no pay
        for (name in listOf("Cancel", "No", "Not now", "Close", "Back", "Dismiss", "Never mind", "Don't", "Dont", "Keep shopping")) {
            val b = el(1, name, "button")
            val v = gate.gate(cmd("tap #1", b), ctx("shop", p, target = b))
            assertTrue("$name: $v", v is Verdict.Confirm && v.meta.cap == null)
        }
        val mixed = el(1, "Canc\u0435l", "button") // a Cyrillic e in "Cancel"
        assertTrue("mixed-script" in codes(gate.gate(cmd("tap #1", mixed), ctx("shop", p, target = mixed))))
    }

    @Test fun aBackOutPrefixThatCarriesARiskWordIsNotABackOut() {
        val p = allow("shop" to listOf(Cap.ACT))
        for (name in listOf("Don't wait, pay", "Keep and pay", "No, buy now")) {
            val b = el(1, name, "button")
            assertEquals(name, "perm:pay", (gate.gate(cmd("tap #1", b), ctx("shop", p, target = b)) as Verdict.Refuse).code)
        }
    }

    @Test fun aBackOutWordOfAnotherLanguageIsABackOut() {
        val p = allow("shop" to listOf(Cap.ACT))
        val b = el(1, "Cancelar", "button")
        val v = gate.gate(cmd("tap #1", b), ctx("shop", p, target = b))
        assertTrue(v.toString(), v is Verdict.Confirm && v.meta.cap == null)
    }

    // ---------- the fail-closed property ----------

    @Test fun anActingCommandNeverPassesWhenTheFrontAppIsOffWhateverElseIsTrue() {
        val rnd = Random(20261219)
        val elements = listOf(
            el(1, "Send", "button", "send"), el(2, "OK", "button", "none"), el(3, "Pay", "button"), el(4, "Search", "textfield", "none"),
            el(5, "Shop", "app", "none", text("opens", "shop")),
        )
        val lines = listOf("tap #1", "tap #2", "tap #3", "type #4 \"x\"", "double #2", "long #3", "focus #4", "scroll down", "drag 1 1 2 2", "press back", "press enter")
        var checked = 0
        repeat(3000) {
            val line = lines[rnd.nextInt(lines.size)]
            val c = cmd(line, *elements.toTypedArray())
            val target = elements[rnd.nextInt(elements.size)].takeIf { rnd.nextBoolean() }
            val mode = listOf(Mode.DRY_RUN, Mode.DRIVE)[rnd.nextInt(2)]
            val others = policy.allowAll()
            val front = listOf("notes", "messages", "zzz")[rnd.nextInt(3)]
            val p = if (front == "zzz") others else others.copy(apps = others.apps - front)
            val v = gate.gate(c, ctx(front, p, mode = mode, target = target))
            assertTrue("$line front=$front target=${target?.name}: $v", v is Verdict.Refuse)
            checked++
        }
        assertTrue(checked > 2000)
    }

    @Test fun everyMutatingVerbIsRefusedWhenNothingIsEnabled() {
        for (v in MUTATING) {
            val c = Command(v, CommandArgs(key = "back", name = "Notes", x = 1.0, y = 1.0), v.word)
            val r = gate.gate(c, ctx("notes", policy.default(), target = null))
            assertTrue("${v.word}: $r", r is Verdict.Refuse && r.code == "perm:app")
        }
    }

    @Test fun anElementWithoutARoleStillDescribesAndGates() {
        val e = Element(kotlinx.serialization.json.buildJsonObject {
            put("id", JsonPrimitive(1))
            put("name", JsonPrimitive("Delete"))
        })
        val c = Command(Verb.TAP, CommandArgs(element = e), "tap #1")
        assertTrue(gate.gate(c, ctx("notes", notes, target = e)) is Verdict.Confirm)
        assertEquals("Tap undefined \"Delete\"", describe(c))
    }
}
