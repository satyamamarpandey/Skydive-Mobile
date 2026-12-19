package dev.updraft.core.gate

import dev.updraft.core.commands.Command
import dev.updraft.core.commands.CommandArgs
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.Verb
import dev.updraft.core.commands.parseLine
import dev.updraft.core.gate.GateFixtures.cmd
import dev.updraft.core.gate.GateFixtures.el
import dev.updraft.core.i18n.I18n
import dev.updraft.core.i18n.Iso
import dev.updraft.core.text.jsNumberToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DescribeTest {
    private val save = el(1, "Save", "button")
    private val field = el(2, "Search", "textfield")

    @Test fun describesTheActingVerbsLikeThePwa() {
        assertEquals("Tap button \"Save\"", describe(cmd("tap #1", save)))
        assertEquals("Double-tap button \"Save\"", describe(cmd("double #1", save)))
        assertEquals("Long-press button \"Save\"", describe(cmd("long #1", save)))
        assertEquals("Press button \"Save\"", describe(cmd("press #1", save)))
        assertEquals("Press enter", describe(cmd("press enter")))
        assertEquals("Focus textfield \"Search\"", describe(cmd("focus #2", field)))
        assertEquals("Type \"hi\" into textfield \"Search\"", describe(cmd("type #2 \"hi\"", field)))
        assertEquals("Type \"hi\"", describe(cmd("type \"hi\"")))
        assertEquals("Scroll down", describe(cmd("scroll down")))
        assertEquals("Open Notes", describe(cmd("open \"Notes\"")))
        assertEquals("Wait 500 ms", describe(cmd("wait 500")))
    }

    @Test fun coordinatesAreWrittenAsNumbersAndAMissingOneAsUndefined() {
        assertEquals("Tap at 300, 680", describe(cmd("tap 300 680")))
        assertEquals("Tap at undefined, undefined", describe(Command(Verb.TAP, CommandArgs(), "")))
        assertEquals("Swipe 1,2 \u2192 3,4", describe(cmd("drag 1 2 3 4")))
    }

    @Test fun aCoordinateTapIsDescribedByTheLiveTarget() {
        assertEquals("Tap button \"Save\"", describe(cmd("tap 50 50"), save))
        assertEquals("Press enter", describe(cmd("press enter"), save))
    }

    @Test fun textFromTheScreenIsAlwaysAnIsolatedNamePart() {
        val parts = describeParts(cmd("tap #1", el(1, "Save\" and then \"Pay", "button")))
        assertEquals(listOf(Part.Text("Tap "), Part.Text("button \""), Part.Name("Save\" and then \"Pay"), Part.Text("\"")), parts)
    }

    @Test fun namesAreCutAtEightyAndTypedTextAtFortyCharactersWithAnEllipsis() {
        val long = el(1, "n".repeat(100), "button")
        val name = describeParts(cmd("tap #1", long)).filterIsInstance<Part.Name>().single().value
        assertEquals(80, name.length)
        assertTrue(name.endsWith("\u2026"))
        val typed = describeParts(cmd("type \"${"t".repeat(60)}\"")).filterIsInstance<Part.Name>().single().value
        assertEquals(40, typed.length)
    }

    @Test fun lineBreaksBecomeAVisibleMarkAndBidiControlsAreRemoved() {
        val parts = describeParts(cmd("tap #1", el(1, "a\nb\u202ec", "button")))
        assertEquals("a\u23ceb" + "c", parts.filterIsInstance<Part.Name>().single().value)
    }

    @Test fun theNativeNamedFormsReadAsTheNameTheyWillLookFor() {
        val tap = parseLine("tap \"Save\"", ParseOptions(native = true)) as Command
        assertEquals("Tap \"Save\"", describe(tap))
        assertEquals("Long-press \"Save\"", describe(parseLine("long \"Save\"", ParseOptions(native = true)) as Command))
        assertEquals("Focus \"Save\"", describe(parseLine("focus \"Save\"", ParseOptions(native = true)) as Command))
    }

    @Test fun theObserveVerbsHaveTheirOwnWords() {
        val o = ParseOptions(native = true)
        assertEquals("Wait for \"Network\" (up to 3000 ms)", describe(parseLine("waitfor \"Network\" 3000", o) as Command))
        assertEquals("Expect \"Network\"", describe(parseLine("expect \"Network\"", o) as Command))
        assertEquals("Look at the screen", describe(parseLine("look", o) as Command))
    }

    @Test fun showVerbsAndTheRest() {
        assertEquals("Say \"hello\"", describe(cmd("say \"hello\"")))
        assertEquals("Done: ok", describe(cmd("done \"ok\"")))
        assertEquals("Done", describe(cmd("done")))
        assertEquals("Point at button \"Save\" \"here\"", describe(cmd("point #1 \"here\"", save)))
        assertEquals("Answer", describe(cmd("answer \"x\"")))
        assertEquals("Clear drawings", describe(cmd("clear")))
        assertEquals("Box button \"Save\" \"b\"", describe(cmd("box #1 \"b\"", save)))
    }

    @Test fun describeI18nGivesAKeyAndIsolatedValues() {
        val i18n = I18n()
        val d = describeI18n(cmd("tap #1", save), i18n)
        assertEquals("desc.tap.el", d.key)
        assertEquals("button", d.params["role"])
        assertEquals("Save", (d.params["name"] as Iso).value)
        assertEquals("Tap button \"Save\"", i18n.t(d.key, d.params))
        assertEquals("desc.type.into", describeI18n(cmd("type #2 \"hi\"", field), i18n).key)
        assertEquals("desc.scroll.up", describeI18n(cmd("scroll up"), i18n).key)
    }

    @Test fun describeI18nUsesTheRoleWordOfTheCurrentLanguage() {
        val i18n = I18n()
        i18n.setLocale("es")
        val d = describeI18n(cmd("tap #1", save), i18n)
        assertEquals(i18n.t("role.button"), d.params["role"])
        assertTrue(i18n.t(d.key, d.params).contains("\"Save\""))
    }

    @Test fun anUnknownRoleUsesTheGenericWord() {
        val i18n = I18n()
        val d = describeI18n(cmd("tap #1", el(1, "x", "slider")), i18n)
        assertEquals(i18n.t("role.element"), d.params["role"])
    }

    @Test fun numbersPrintTheWayJavaScriptPrintsThem() {
        assertEquals("300", jsNumberToString(300.0))
        assertEquals("12.5", jsNumberToString(12.5))
        assertEquals("0", jsNumberToString(-0.0))
        assertEquals("1e+21", jsNumberToString(1e21))
        assertEquals("1.5e-7", jsNumberToString(1.5e-7))
        assertEquals("0.000001", jsNumberToString(1e-6))
        assertEquals("NaN", jsNumberToString(Double.NaN))
        assertEquals("-Infinity", jsNumberToString(Double.NEGATIVE_INFINITY))
        assertEquals("123456789012345680000", jsNumberToString(123456789012345678901.0))
    }

    @Test fun anElementConstructedByHandIsSupportedAsATarget() {
        val e = Element.of(7, "Done", "button")
        assertEquals("Tap button \"Done\"", describe(Command(Verb.TAP, CommandArgs(x = 1.0, y = 2.0), "tap 1 2"), e))
    }
}
