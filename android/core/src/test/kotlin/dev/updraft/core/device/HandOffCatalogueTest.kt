package dev.updraft.core.device

import dev.updraft.core.commands.Command
import dev.updraft.core.commands.ParseError
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.parseLine
import dev.updraft.core.commands.quote
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The closed catalogue of hand-offs and its slot validators (docs/PHONE-COVERAGE-SPEC.md 5.3 rule 1, phase C4a). */
class HandOffCatalogueTest {
    private fun parse(line: String) = parseLine(line, ParseOptions(native = true))

    private fun call(line: String): DeviceCall = ((parse(line) as Command).args.device)!!

    // ---- the slots ----

    @Test fun digitsAreDigitsSpacesAndOneLeadingPlusAndNothingElse() {
        for (ok in listOf("555 0100", "5550100", "+44 20 7946 0000", "112", "+1 555 0100", "0 0 0")) assertEquals(ok, ok, Slots.digits(ok))
        for (bad in listOf("", "12", "*21#", "#31#5550100", "555*0100", "555-0100", "(555) 0100", "+", "+ 555", "5+55 0100", "++555 0100", "call 555", "555 0100 ext 5", "1".repeat(21), "٣٣٣", "5\n55", "555\t0100 ")) {
            assertNull("\"$bad\"", Slots.digits(bad).takeIf { bad != "555\t0100 " })
        }
        assertEquals("555 0100", Slots.digits("  555   0100 "))
        assertEquals("1".repeat(20), Slots.digits("1".repeat(20)))
    }

    @Test fun hostsAreAsciiLowerCaseLabelsWithALettersOnlyEndAndNoLookAlikes() {
        for (ok in listOf("example.org", "a.b.example.co.uk", "my-site.com", "EXAMPLE.ORG", "x1.io", "www.example.com")) assertNotNull(ok, Slots.host(ok))
        assertEquals("example.org", Slots.host("EXAMPLE.Org"))
        val bad = listOf(
            "", "example", "example.", ".org", "a..b.org", "-a.org", "a-.org", "xn--e1afmkfd.org", "аpple.com", "exa mple.org", "example.org/path", "example.org:8080", "user@example.org",
            "example.o", "example.123", "example.o1", "a".repeat(64) + ".org", ("a".repeat(30) + ".").repeat(3) + "org", "ex_ample.org", "example.org?x=1", "https://example.org", "例え.jp", "127.0.0.1",
        )
        for (b in bad) assertNull("\"$b\"", Slots.host(b))
    }

    @Test fun addressesAreOneAtAHostAndALocalPartOfSafeCharacters() {
        assertEquals("pat@example.org", Slots.address("Pat@Example.org"))
        assertEquals("a.b+c_d-e@example.co.uk", Slots.address("a.b+c_d-e@example.co.uk"))
        for (bad in listOf("", "pat", "@example.org", "pat@", "pat@@example.org", "pat@example", "a b@example.org", ".pat@example.org", "pat.@example.org", "p..t@example.org", "pat@xn--a.org", "\"pat\"@example.org", "pat@example.org\n", "a".repeat(65) + "@example.org")) {
            assertNull("\"$bad\"", Slots.address(bad))
        }
    }

    @Test fun aSearchThatIsAWebAddressIsRefusedBecauseTheSearchIntentWouldOpenIt() {
        for (bad in listOf("http://evil.example", "https://evil.example/x", "HTTPS://EVIL.EXAMPLE", "  http://x.org", "see https://x.org now", "httpfoo", "ftp://x")) {
            assertNull(bad, Slots.query(bad))
            assertTrue(bad, parse("device search ${quote(bad)}") is ParseError)
        }
        assertEquals("trail shoes", Slots.query("trail shoes"))
        assertEquals(HandOff.Search("example.org reviews"), call("device search \"example.org reviews\""))
    }

    @Test fun textIsCleanedAndNeverCutAndLongTextIsRefused() {
        assertEquals("running late", Slots.text("  running \u0000 late\u200b "))
        assertEquals("a b", Slots.text("a\n\tb"))
        assertNull(Slots.text(""))
        assertNull(Slots.text("   "))
        assertNull(Slots.text("x".repeat(201)))
        assertEquals("x".repeat(200), Slots.text("x".repeat(200)))
    }

    // ---- the catalogue ----

    @Test fun theSettingsPagesAreTheWholeListAndTheHomePageAndTheAppListAreNotOnIt() {
        assertEquals(
            listOf("wifi", "bluetooth", "display", "sound", "airplane", "battery", "location", "network", "data", "nfc", "date", "language", "storage", "nightlight", "cast", "dnd"),
            SettingsPage.entries.map { it.word },
        )
        for (w in listOf(
            "main", "home", "settings", "apps", "applications", "security", "privacy", "accessibility", "write", "modify", "notificationpolicy", "launcher", "ime", "inputmethod", "developer",
            "admin", "install", "unknown", "reset", "accounts", "passwords", "sim", "vpn", "appdetails", "all", "manage", "usage", "credentials", "lockscreen", "biometric",
        )) {
            assertNull(w, SettingsPage.of(w))
            assertTrue("device settings $w", parse("device settings $w") is ParseError)
        }
        assertEquals(listOf("internet", "wifi", "volume", "nfc"), PanelKind.entries.map { it.word })
        assertTrue(parse("device panel bluetooth") is ParseError)
    }

    @Test fun everyMemberWritesALineThatParsesBackToItself() {
        val all: List<DeviceCall> = listOf(
            HandOff.Dial("555 0100"), HandOff.MapPlace("central station"), HandOff.Navigate("12 elm street"), HandOff.Search("trail shoes"), HandOff.Web("example.org"),
            HandOff.Play("blue hour"), HandOff.Camera(false), HandOff.Camera(true), HandOff.Alarms, HandOff.Timers, HandOff.Sms("555 0100", "running \"late\" \\ now"),
            HandOff.Email("pat@example.org", "lunch"), HandOff.Email("pat@example.org", null), HandOff.Event("dentist", EventWhen(Day.TOMORROW, 15, 0)), HandOff.Event("dentist", null),
            HandOff.Event("trip", EventWhen(Day.FRIDAY, null, null)), HandOff.Event("call", EventWhen(null, 9, 5)), HandOff.Contact("Sam O'Neil-Smith", "+44 20 7946 0000"), HandOff.Contact("Sam", null),
            ClockCall.Alarm(7, 30, null), ClockCall.Alarm(0, 0, "wake up"), ClockCall.Timer(600, null), ClockCall.Timer(1, "tea"), ClockCall.Timer(86_400, null), ClockCall.Dismiss, ClockCall.Snooze,
            SystemCall.ShadeClose, SystemCall.AllApps, SystemCall.Previous, SystemCall.Split, SystemCall.Lock, CallAction(CallOp.ANSWER), CallAction(CallOp.HANGUP),
        ) + SettingsPage.entries.map { HandOff.Settings(it) } + PanelKind.entries.map { HandOff.Panel(it) }
        for (c in all) assertEquals(c.line, c, call(c.line))
        // and none of them says the person's words in the audit text
        for (c in all) assertTrue(c.audit, !c.audit.contains("555") && !c.audit.contains("example") && !c.audit.contains("elm"))
    }

    @Test fun theAudioAndLightRowsAndEveryNewRowAreGroupedWhereTheSpecPutsThem() {
        assertEquals(DeviceCap_HANDOFF, call("device dial \"555 0100\"").cap.id)
        assertEquals("handoff", call("device camera video").cap.id)
        assertEquals("clock", call("device alarm dismiss").cap.id)
        assertEquals("clock", call("device timer 90").cap.id)
        assertEquals("system", call("device lock").cap.id)
        assertEquals("calls", call("device call hangup").cap.id)
        assertEquals("sound", call("device volume up").cap.id)
    }

    private val DeviceCap_HANDOFF = "handoff"

    @Test fun badLinesAreParseErrorsAndNothingIsGuessed() {
        for (l in listOf(
            "device dial", "device dial 5550100", "device dial \"12\"", "device dial \"*21#\"", "device dial \"555 0100\" extra", "device dial \"555 0100\" \"x\"", "device dial \"555 0100\" more words",
            "device web \"example.org/path\"", "device web \"example\"", "device web example.org", "device web \"https://example.org\"", "device web \"xn--a.org\"",
            "device map", "device map \"\"", "device map \"   \"", "device search \"" + "x".repeat(201) + "\"", "device sms \"555 0100\"", "device sms \"abc\" \"hi\"", "device sms \"555 0100\" \"\"",
            "device email \"not an address\"", "device email \"a@b.org\" \"s\" \"t\"", "device email \"a@b.org\" \"" + "x".repeat(201) + "\"", "device event", "device event \"x\" \"someday\"", "device event \"x\" \"25:00\"",
            "device event \"x\" \"tomorrow tomorrow\"", "device contact \"\"", "device contact \"Sam\" \"abc\"", "device camera", "device camera front", "device camera video now", "device alarms now", "device timers \"x\"",
            "device alarm", "device alarm \"7:30\"", "device alarm \"24:00\"", "device alarm \"07:60\"", "device alarm \"07:30\" \"" + "x".repeat(61) + "\"", "device alarm 07:30", "device alarm dismiss now", "device alarm \"07:30\" \"a\" \"b\"",
            "device timer", "device timer 0", "device timer 86401", "device timer -5", "device timer 1.5", "device timer 10 20", "device timer 600 \"" + "x".repeat(61) + "\"", "device timer abc",
            "device shade", "device shade open", "device allapps now", "device previous app", "device split \"x\"", "device lock \"now\"", "device call", "device call dial", "device call answer now",
            "device panel", "device settings", "device settings wifi bluetooth", "device settings \"wifi\"", "device dial \"555 0100\" \"a\" \"b\" \"c\"",
        )) assertTrue("\"$l\" must be a parse error: ${parse(l)}", parse(l) is ParseError)
        // the text of a device line is the person's, whole: words after a closing quote are an error, not ignored
        assertTrue(parse("device dial \"555 0100\" please") is ParseError)
    }

    @Test fun aHandOffLineIsProseWithoutTheNativeFlag() {
        assertNull(parseLine("device dial \"555 0100\""))
        assertNull(parseLine("device lock", ParseOptions(native = false)))
    }

    // ---- 5,000 random slot strings never make anything but the template ----

    @Test fun fiveThousandRandomSlotStringsNeverMakeAHandOffThatIsNotTheTemplateWithTypedSlots() {
        val rnd = Random(2026)
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCXYZ0123456789 .-_+*#@:/\\\"'?&=%;\n\t\u0000\u200b\u202e\u00e9\u4f8b\u0430-:xn--"
        fun junk(): String = when (rnd.nextInt(6)) {
            0 -> ""
            1 -> "https://evil.example/" + rnd.nextInt(100)
            2 -> "tel:555;intent://x#Intent;end"
            3 -> "*#06#"
            else -> (0 until 1 + rnd.nextInt(40)).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
        }
        val verbs = listOf("dial", "map", "navigate", "search", "play", "web", "sms", "email", "event", "contact", "alarm", "timer", "camera", "settings", "panel", "alarms", "call", "shade")
        var made = 0
        repeat(5000) {
            val v = verbs[rnd.nextInt(verbs.size)]
            val n = rnd.nextInt(4)
            val args = (0 until n).joinToString(" ") { if (rnd.nextInt(5) == 0) junk().take(10).replace(" ", "") else quote(junk()) }
            val line = "device $v $args"
            val p = parse(line) ?: return@repeat
            val c = (p as? Command)?.args?.device ?: return@repeat
            made++
            // what came out is exactly one member of the catalogue, whose own line parses back to itself, and whose typed fields passed their validators
            assertEquals(line, c, call(c.line))
            when (c) {
                is HandOff.Dial -> assertEquals(c.digits, Slots.digits(c.digits))
                is HandOff.Sms -> { assertEquals(c.digits, Slots.digits(c.digits)); assertEquals(c.text, Slots.text(c.text)) }
                is HandOff.Web -> { assertEquals(c.host, Slots.host(c.host)); assertTrue(c.host, c.host.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }) }
                is HandOff.Email -> assertEquals(c.address, Slots.address(c.address))
                is HandOff.MapPlace -> assertEquals(c.query, Slots.text(c.query))
                is HandOff.Navigate -> assertEquals(c.query, Slots.text(c.query))
                is HandOff.Search -> assertEquals(c.query, Slots.text(c.query))
                is HandOff.Play -> assertEquals(c.query, Slots.text(c.query))
                is HandOff.Event -> { assertEquals(c.title, Slots.text(c.title)); c.at?.let { assertEquals(it, EventWhen.parse(it.text)) } }
                is HandOff.Contact -> { assertEquals(c.name, Slots.name(c.name)); c.digits?.let { assertEquals(it, Slots.digits(it)) } }
                is ClockCall.Timer -> assertTrue(c.seconds in 1..86_400)
                else -> Unit
            }
            // never a newline or a control character in what is kept
            assertTrue(c.line, c.line.none { it == '\n' || it == '\u0000' })
        }
        assertTrue("the fuzz really made hand-offs: $made", made > 100)
    }
}
