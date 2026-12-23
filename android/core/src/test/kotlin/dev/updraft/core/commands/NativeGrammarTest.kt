package dev.updraft.core.commands

import dev.updraft.core.golden.Golden
import dev.updraft.core.golden.GoldenRegistry
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeGrammarTest {
    private val native = ParseOptions(native = true)
    private val bounds = Bounds(360.0, 720.0)

    private fun cmd(line: String, opts: ParseOptions = native): Command = parseLine(line, opts) as Command

    // ---- the native additions (docs/NATIVE-APPS-SPEC.md 4.13) ----

    @Test fun tapByNameParses() {
        val c = cmd("tap \"Network & internet\"")
        assertEquals(Verb.TAP, c.verb)
        assertEquals("Network & internet", c.args.target)
        assertNull(c.args.x)
    }

    @Test fun longAndFocusByNameParse() {
        assertEquals("Wi-Fi", cmd("long \"Wi-Fi\"").args.target)
        assertEquals(Verb.LONG, cmd("long \"Wi-Fi\"").verb)
        assertEquals("Search", cmd("focus \"Search\"").args.target)
        assertEquals(Verb.FOCUS, cmd("focus \"Search\"").verb)
    }

    @Test fun aliasesWorkWithNames() {
        assertEquals(Verb.TAP, cmd("click \"OK\"").verb)
        assertEquals(Verb.LONG, cmd("hold \"OK\"").verb)
        assertEquals(Verb.LONG, cmd("rightclick \"OK\"").verb)
    }

    @Test fun nameTargetsAreOffInTheJavaScriptGrammar() {
        val e = parseLine("tap \"Network\"") as ParseError
        assertEquals("tap needs X Y or #N", e.error)
        assertTrue(parseLine("focus \"Search\"") is ParseError)
    }

    @Test fun emptyNameIsAnError() {
        assertEquals("tap needs X Y or #N", (parseLine("tap \"  \"", native) as ParseError).error)
        assertTrue(parseLine("focus \"\"", native) is ParseError)
    }

    @Test fun nameTargetIsCutAtTheLabelLimit() {
        assertEquals(MAX_LABEL_CHARS, cmd("tap \"" + "a".repeat(300) + "\"").args.target!!.length)
    }

    @Test fun coordinatesAndElementsStillWinOverNames() {
        assertEquals(10.0, cmd("tap 10 20").args.x!!, 0.0)
        val table = listOf(Element.of(3, "Send", "button", 0, 0, 10, 10))
        assertEquals(3, cmd("tap #3", ParseOptions(elements = table, native = true)).args.element!!.id)
    }

    @Test fun doubleAndMoveTakeNoNames() {
        assertTrue(parseLine("double \"OK\"", native) is ParseError)
        assertTrue(parseLine("move \"OK\"", native) is ParseError)
    }

    @Test fun globalActionsAreKeysOnNativeOnly() {
        for (k in listOf("recents", "notifications", "quicksettings")) {
            assertEquals(k, cmd("press $k").args.key)
            assertEquals("press: unknown key $k", (parseLine("press $k") as ParseError).error)
        }
        assertEquals("home", cmd("press home").args.key)
        assertEquals("press: unknown key quick", (parseLine("press quick", native) as ParseError).error)
    }

    @Test fun waitForParsesTextAndMilliseconds() {
        val c = cmd("waitfor \"Network\" 3000")
        assertEquals(Verb.WAITFOR, c.verb)
        assertEquals("Network", c.args.text)
        assertEquals(3000.0, c.args.ms!!, 0.0)
    }

    @Test fun waitForIsCappedAtThirtySecondsAndDefaultsToThree() {
        assertEquals(30_000.0, cmd("waitfor \"x\" 99999").args.ms!!, 0.0)
        assertEquals(0.0, cmd("waitfor \"x\" 0").args.ms!!, 0.0)
        assertEquals(DEFAULT_WAITFOR_MS.toDouble(), cmd("waitfor \"x\"").args.ms!!, 0.0)
        assertEquals(1200.0, cmd("waitfor 1200 \"x\"").args.ms!!, 0.0)
    }

    @Test fun waitForErrorsAreMessagesForTheModel() {
        assertEquals("waitfor needs \"text\" MS", (parseLine("waitfor", native) as ParseError).error)
        assertEquals("waitfor needs \"text\" MS", (parseLine("waitfor \"x\" soon", native) as ParseError).error)
        assertEquals("waitfor needs \"text\" MS", (parseLine("waitfor \"\" 100", native) as ParseError).error)
    }

    @Test fun expectParsesAQuotedText() {
        val c = cmd("expect \"Wi-Fi\"")
        assertEquals(Verb.EXPECT, c.verb)
        assertEquals("Wi-Fi", c.args.text)
        assertEquals("expect needs \"text\"", (parseLine("expect", native) as ParseError).error)
    }

    @Test fun expectAtTheStartOfProseStaysProse() {
        assertNull(parseLine("Expect the page to load in a second", native))
        assertNull(parseLine("expect Done", native))
    }

    @Test fun lookIsTheBareWordOnly() {
        assertEquals(Verb.LOOK, cmd("look").verb)
        assertEquals(Verb.LOOK, cmd("- look").verb)
        assertNull(parseLine("look at the settings page", native))
        assertNull(parseLine("look.", native))
    }

    @Test fun newVerbsAreProseInTheJavaScriptGrammar() {
        assertNull(parseLine("look"))
        assertNull(parseLine("waitfor \"x\" 100"))
        assertNull(parseLine("expect \"x\""))
    }

    @Test fun inkPrefixAndStreamingWorkForNativeVerbs() {
        assertEquals(Verb.LOOK, cmd("ink look").verb)
        val p = LineParser(native)
        assertEquals(emptyList<ParsedLine>(), p.feed("waitfor \"Netw"))
        val out = p.feed("ork\" 500\ntap \"Network\"\nlook")
        assertEquals(2, out.size)
        assertEquals(Verb.WAITFOR, (out[0] as Command).verb)
        assertEquals("Network", (out[1] as Command).args.target)
        assertEquals(Verb.LOOK, (p.flush().single() as Command).verb)
        assertEquals(3, p.count)
    }

    // ---- verb sets ----

    @Test fun everyActingFormIsMutatingAndNoNewVerbIsInGuide() {
        for (line in listOf("tap \"A\"", "long \"A\"", "focus \"A\"", "press recents", "press notifications", "press quicksettings")) {
            assertTrue(line, cmd(line).verb in MUTATING)
        }
        for (v in OBSERVE_VERBS) {
            assertFalse(v.word, v in GUIDE_VERBS)
            assertFalse(v.word, v in MUTATING)
        }
        assertTrue(GUIDE_VERBS.none { it in MUTATING })
        assertEquals(22, VERBS.size)
        assertEquals(31, NATIVE_VERBS.size) // 22 + waitfor, expect, look + device + edit, zoom, scrollto, set + read
        assertEquals(Verb.entries.toSet(), NATIVE_VERBS)
    }

    // ---- parity: existing lines parse identically on native drivers ----

    @Test fun nativeGrammarParsesEveryRecordedLineLikeJavaScriptExceptTheNewForms() {
        var compared = 0
        var upgraded = 0
        for (c in Golden.cases("commands")) {
            if (c.function != "parseLine") continue
            val line = c.args[0].jsonPrimitive.content
            val opts = GoldenRegistry.options(c.args.getOrNull(1))
            val js = parseLine(line, opts)
            val nat = parseLine(line, opts.copy(native = true))
            when {
                js is Command || js == null && nat == null -> {
                    assertEquals("${c.hash} $line", js, nat)
                    compared++
                }
                js == null -> {
                    // prose in JS: a native command only for the three new verbs
                    assertTrue("${c.hash} $line", (nat as Command).verb in OBSERVE_VERBS)
                    upgraded++
                }
                else -> {
                    // an error in JS stays the same error unless a native form now parses
                    if (nat is ParseError) assertEquals("${c.hash} $line", js, nat) else upgraded++
                }
            }
        }
        assertTrue("compared only $compared", compared > 900)
        assertTrue(upgraded >= 0)
    }

    @Test fun nativeSessionsMatchTheRecordedLineParserSessions() {
        var n = 0
        for (c in Golden.cases("commands")) {
            if (!c.isSession) continue
            val js = GoldenRegistry.runSession(c.args, c.calls)
            val nat = GoldenRegistry.runSession(c.args, c.calls, native = true)
            assertEquals(c.hash, js.first.toString(), nat.first.toString())
            assertEquals(c.hash, js.second.toString(), nat.second.toString())
            n++
        }
        assertTrue(n >= 60)
    }

    @Test fun bareCommandsStillHaveTheirJavaScriptBehaviourOnNative() {
        assertEquals("tap needs X Y or #N", (parseLine("tap", native) as ParseError).error)
        assertEquals("focus needs #N", (parseLine("focus", native) as ParseError).error)
        assertEquals(listOf("say \"hi\""), parseAll("say \"hi\"", native).map { it.raw })
        assertNotNull(parseLine("scroll down", ParseOptions(bounds = bounds, native = true)))
    }

    // ---- JavaScript number and string corner cases ----

    @Test fun mathRoundGoesTowardPositiveInfinity() {
        assertEquals(3.0, (parseLine("tap 2.5 -2.5") as Command).args.x!!, 0.0)
        assertEquals(-2.0, (parseLine("tap 2.5 -2.5") as Command).args.y!!, 0.0)
    }

    @Test fun roundingKeepsTheSignOfZeroLikeJavaScript() {
        val j = (parseLine("tap 0 -0.3") as Command).args.toJson()
        assertEquals("{\"\$n\":\"-0\"}", j["y"].toString())
    }

    @Test fun lineParserKeepsProseAndErrorsAndIndexes() {
        val p = LineParser(ParseOptions(bounds = bounds))
        val out = p.feed("Sure, here you go\ntap 5 5\ntap 999 5\n")
        assertEquals(2, out.size)
        assertEquals(listOf("Sure, here you go"), p.prose)
        assertEquals(1, p.errors.size)
        assertEquals(1, out[1].index)
        assertEquals(2, p.count)
        assertEquals("tap", out[0].toJson()["verb"]!!.jsonPrimitive.content)
    }

    @Test fun cleanLineUnwrapsCallsBulletsAndFences() {
        assertEquals("tap 10 20", cleanLine("1. `tap(10, 20)`"))
        assertEquals("", cleanLine("```kotlin"))
        assertEquals("say \"a, 1\"", cleanLine("- say \u201Ca, 1\u201D"))
    }

    // ---- name resolution ----

    private val rows = listOf(
        Element.of(1, "Network & internet", "button"),
        Element.of(2, "Wi-Fi", "switch"),
        Element.of(3, "Wi-Fi calling", "switch"),
        Element.of(4, "Battery", "button"),
        Element.of(5, "Battery", "button"),
    )

    @Test fun resolveByNameTakesTheExactMatchFirst() {
        assertEquals(2, (NameResolver.resolve("wi-fi", rows) as NameMatch.Found).element.id)
        assertEquals(1, (NameResolver.resolve("Network", rows) as NameMatch.Found).element.id)
    }

    @Test fun resolveByNameFoldsCaseAndAccents() {
        val r = listOf(Element.of(7, "Caf\u00E9", "button"))
        assertEquals(7, (NameResolver.resolve("CAFE", r) as NameMatch.Found).element.id)
    }

    @Test fun resolveByNameIsNoneOrAmbiguousNeverAGuess() {
        assertEquals(NameMatch.None, NameResolver.resolve("Bluetooth", rows))
        assertEquals(NameMatch.None, NameResolver.resolve("", rows))
        assertEquals(NameMatch.Ambiguous(2), NameResolver.resolve("Battery", rows))
        assertEquals(NameMatch.Ambiguous(2), NameResolver.resolve("wi", rows))
    }

    @Test fun waitForAndExpectChecksUseContains() {
        assertTrue(NameResolver.isOnScreen("fi call", rows))
        assertFalse(NameResolver.isOnScreen("Bluetooth", rows))
        assertFalse(NameResolver.isOnScreen("", rows))
    }
}
