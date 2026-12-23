package dev.updraft.core.instant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phrases of the hand-offs, the clock and the system rows (docs/PHONE-COVERAGE-SPEC.md 5.1, 5.3; phases C4 and C5): what they say and what they never take. */
class DeviceMatcherC4Test {
    private var now = 1_000_000L
    private val m = DeviceMatcher { now }
    private val size = ScreenSize(1080.0, 2400.0)

    private fun lines(p: String): String? = (m.match(p, size, listOf("en")) as? DeviceMatch.Lines)?.text?.trimEnd('\n')

    @Test fun theTableOfHandOffClockAndSystemPhrases() {
        val table = listOf(
            "dial 555 0100" to "device dial \"555 0100\"", "Dial 555-0100." to "device dial \"5550100\"", "please dial the number 555 0100" to "device dial \"555 0100\"",
            "dial five five five oh one zero zero" to "device dial \"5550100\"", "dial plus 44 20 7946 0000" to "device dial \"+44 20 7946 0000\"", "put 555 0100 in the dialer" to "device dial \"555 0100\"",
            "navigate to the central station" to "device navigate \"central station\"", "navigate to 12 Elm Street" to "device navigate \"12 Elm Street\"", "directions to the airport" to "device navigate \"airport\"",
            "get directions to Pat's place" to "device navigate \"Pat's place\"", "take me to an old mill" to "device navigate \"old mill\"", "route to home depot" to "device navigate \"home depot\"",
            "show on the map the central station" to "device map \"central station\"", "map of Paris" to "device map \"Paris\"", "find on the map a pharmacy" to "device map \"pharmacy\"",
            "search the web for trail shoes" to "device search \"trail shoes\"", "web search weather in oslo" to "device search \"weather in oslo\"", "search online for cheap flights" to "device search \"cheap flights\"",
            "open the website example dot org" to "device web \"example.org\"", "open website www dot example dot co dot uk" to "device web \"www.example.co.uk\"", "go to the website my-site dot com" to "device web \"my-site.com\"",
            "browse to example.org" to "device web \"example.org\"", "play the song blue hour" to "device play \"blue hour\"", "play the artist the beatles" to "device play \"the beatles\"",
            "play music by miles davis" to "device play \"miles davis\"", "camera in video mode" to "device camera video", "open the video camera" to "device camera video",
            "show my alarms" to "device alarms", "show alarms" to "device alarms", "show my timers" to "device timers", "show the timers" to "device timers",
            "open display settings" to "device settings display", "wifi settings" to "device settings wifi", "wi-fi settings" to "device settings wifi", "bluetooth settings" to "device settings bluetooth",
            "airplane mode settings" to "device settings airplane", "battery saver settings" to "device settings battery", "mobile network settings" to "device settings network",
            "location settings" to "device settings location", "language settings" to "device settings language", "date and time settings" to "device settings date", "show sound settings" to "device settings sound",
            "open do not disturb settings" to "device settings dnd", "night light settings" to "device settings nightlight", "storage settings" to "device settings storage",
            "wifi panel" to "device panel wifi", "internet panel" to "device panel internet", "open the volume panel" to "device panel volume", "show the nfc panel" to "device panel nfc",
            "text 555 0100 saying running late" to "device sms \"555 0100\" \"running late\"", "message 555 0100 saying call me when you land" to "device sms \"555 0100\" \"call me when you land\"",
            "text 555 0100 that says hello there." to "device sms \"555 0100\" \"hello there\"",
            "email pat at example dot org about lunch" to "device email \"pat@example.org\" \"lunch\"", "email pat at example dot org" to "device email \"pat@example.org\"",
            "write an email to john dot smith at example dot com about the new plan" to "device email \"john.smith@example.com\" \"the new plan\"",
            "new event dentist tomorrow at 3 pm" to "device event \"dentist\" \"tomorrow 15:00\"", "new event team lunch on friday at noon" to "device event \"team lunch\" \"friday 12:00\"",
            "new event holiday on monday" to "device event \"holiday\" \"monday\"", "create an event birthday party" to "device event \"birthday party\"", "new event call mum at 7 pm" to "device event \"call mum\" \"19:00\"",
            "new contact Sam 555 0100" to "device contact \"Sam\" \"555 0100\"", "add a contact Sam O'Neil plus 44 20 7946 0000" to "device contact \"Sam O'Neil\" \"+44 20 7946 0000\"", "new contact Sam" to "device contact \"Sam\"",
            "set an alarm for 7 30 in the morning" to "device alarm \"07:30\"", "wake me at 6 pm" to "device alarm \"18:00\"", "alarm for 19:45" to "device alarm \"19:45\"", "set an alarm for noon" to "device alarm \"12:00\"",
            "set an alarm for half past six in the evening" to "device alarm \"18:30\"", "timer 10 minutes" to "device timer 600", "set a timer for 90 seconds" to "device timer 90", "timer for an hour and a half" to "device timer 5400",
            "start a 5 minute timer" to "device timer 300", "set a timer for twenty minutes" to "device timer 1200", "dismiss the alarm" to "device alarm dismiss", "turn off the alarm" to "device alarm dismiss", "snooze" to "device alarm snooze",
            "snooze the alarm" to "device alarm snooze", "close notifications" to "device shade close", "close the shade" to "device shade close", "show all apps" to "device allapps", "previous app" to "device previous",
            "switch back" to "device previous", "switch to the last app" to "device previous", "split screen" to "device split", "split the screen" to "device split", "lock the phone" to "device lock", "lock my phone" to "device lock",
            "answer" to "device call answer", "answer the call" to "device call answer", "pick up" to "device call answer", "hang up" to "device call hangup", "end the call" to "device call hangup",
        )
        assertTrue(table.size >= 90)
        for ((said, line) in table) assertEquals(said, line, lines(said))
    }

    @Test fun theTableOfSentencesThatAreNotPhrasesAndFallThrough() {
        val not = listOf(
            "dial", "dial 12", "dial the dentist", "dial 555 0100 and then call", "dial *21#", "navigate", "navigate to", "directions", "search the web", "search for shoes", "search the web for",
            "open the website", "open the website example", "open the website example dot", "open the website example org", "open the website xn dash a dot org", "open the website a dot dot org",
            "play the song", "play a song", "play music", "text 555 0100", "text mum saying hi", "text 555 0100 saying", "email pat", "email pat at example", "email pat at example dot org about", "new event", "new contact",
            "set an alarm", "set an alarm for", "set an alarm for soon", "set an alarm for 7 99", "timer", "timer for", "timer for a while", "timer ten apples", "set a timer for 10", "alarm", "alarm for", "wake me",
            "snoozing", "dismiss", "dismiss the notification", "close", "close the app", "close the door", "show", "show apps", "all", "split", "lock", "lock it", "lock the door", "answer the question", "answer me",
            "hang", "hang the picture", "end", "end it", "previous", "last", "switch", "open the camera app please call mum", "camera", "wifi", "bluetooth", "settings", "display settings and brightness",
            "map", "mapping", "show my", "show my calendar", "text", "message", "pick", "pick up the groceries", "alarm off the house",
        )
        for (s in not) assertNull(s, lines(s))
    }

    @Test fun openingWordsAreFlaggedSoAnAppOfThatNameWinsAndNothingElseIs() {
        fun label(p: String) = (m.match(p, size, listOf("en")) as DeviceMatch.Lines).openLabel
        assertEquals("camera", label("open the camera"))
        assertEquals("camera", label("open camera"))
        assertEquals("camera", label("launch the camera"))
        assertEquals("display settings", label("open display settings"))
        assertEquals("all apps", label("open all apps"))
        assertNull(label("dial 555 0100"))
        assertNull(label("camera in video mode"))
        assertNull(label("show alarms"))
        assertNull("a phrase with a slot is not an app name", label("open the website example dot org"))
    }

    @Test fun anAmbiguousTimeIsAskedOnceAndOnlyTheNextUtteranceMayAnswerIt() {
        val first = m.match("set an alarm for 7 30", size, listOf("en"))
        assertTrue(first is DeviceMatch.Say)
        assertEquals("Morning or evening?", (first as DeviceMatch.Say).text)
        assertEquals("device alarm \"19:30\"", (m.match("in the evening", size, listOf("en")) as DeviceMatch.Lines).text.trim())
        assertNull("answered once", m.match("evening", size, listOf("en")))
        // "numbered" only asks what the words are: it neither asks nor forgets
        m.match("set an alarm for 8", size, listOf("en"))
        assertNull(m.numbered("morning", listOf("en")))
        assertEquals("device alarm \"08:00\"", (m.match("morning", size, listOf("en")) as DeviceMatch.Lines).text.trim())
        // "evening" with nothing asked is nothing
        assertNull(m.match("evening", size, listOf("en")))
        // an event asks the same way and keeps its title and day
        val ev = m.match("new event dentist tomorrow at three", size, listOf("en"))
        assertTrue(ev is DeviceMatch.Say)
        assertEquals("device event \"dentist\" \"tomorrow 15:00\"", (m.match("afternoon", size, listOf("en")) as DeviceMatch.Lines).text.trim())
    }

    @Test fun aTimerOutOfRangeIsSaidAndASlotThatIsTooLongIsNotAPhrase() {
        val r = m.match("timer 30 hours", size, listOf("en"))
        assertTrue(r is DeviceMatch.Say)
        assertEquals("A timer can be from 1 second to 24 hours.", (r as DeviceMatch.Say).text)
        assertNull(lines("search the web for " + "x".repeat(300)))
        assertNull(lines("navigate to " + "x ".repeat(200)))
    }

    @Test fun noPhraseOfAnotherLanguageReadsAsAHandOffAndEnglishIsStillTried() {
        assertEquals("device dial \"555 0100\"", (m.match("dial 555 0100", size, listOf("de")) as DeviceMatch.Lines).text.trim())
        assertNull(m.match("wähle 555 0100", size, listOf("de")))
    }
}
