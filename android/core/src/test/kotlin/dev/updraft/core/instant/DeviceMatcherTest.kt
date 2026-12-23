package dev.updraft.core.instant

import dev.updraft.core.data.SharedData
import dev.updraft.core.overlay.NumberCommand
import dev.updraft.core.overlay.NumberCommands
import dev.updraft.core.text.fold
import dev.updraft.core.voice.EarlyMatcher
import dev.updraft.core.voice.SpokenControl
import java.io.File
import java.util.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/PHONE-COVERAGE-SPEC.md 5.1 and 5.5: the device phrases, matched strictly, and never over what the instant grammar already means. */
class DeviceMatcherTest {
    private var now = 0L
    private val m = DeviceMatcher { now }
    private val size = ScreenSize(360.0, 640.0)
    private fun match(p: String, scrollAt: Long? = null) = m.match(p, size, listOf("en"), scrollAt)
    private fun lines(p: String): String? = (match(p) as? DeviceMatch.Lines)?.text
    private fun names(p: String): List<String>? = (match(p) as? DeviceMatch.ByName)?.names

    private val grammar = DeviceGrammars.get("en")!!

    // ---- the words of commands that exist (5.5) ----

    @Test fun tapClickAndPressWithANameAreTapByName() {
        assertEquals(listOf("Send"), names("tap Send"))
        assertEquals(listOf("Search"), names("click Search"))
        assertEquals(listOf("Next"), names("press Next"))
        assertEquals(listOf("Sign in"), names("tap Sign in"))
    }

    @Test fun theNameIsTakenAsSpokenAndAnArticleOrRoleWordIsAnotherCandidate() {
        assertEquals(listOf("Send button", "Send"), names("click on the Send button"))
        assertEquals(listOf("Photos"), names("tap the Photos"))
    }

    @Test fun pressWithAKeyWordIsTheInstantGrammarsAndNeverATapByName() {
        for (k in listOf("enter", "back", "home", "search", "tab", "escape", "space", "left", "delete")) assertNull(k, match("press $k"))
        assertEquals("press enter\n", InstantMatcher { now }.match("press enter", size, listOf("en")))
    }

    @Test fun aNumberIsNotAName() {
        assertNull(match("tap 2"))
        assertNull(match("click five"))
        assertNull(match("press 12"))
    }

    @Test fun aSentenceThatJoinsTwoThingsFallsThrough() {
        assertNull(match("tap Send and then go back"))
        assertNull(match("click the button and type hello"))
        assertNull(match("press and hold the power button and wait"))
        assertNull(match("tap one two three four five six seven"))
    }

    @Test fun aNameWithOddCharactersIsNotAName() {
        assertNull(match("tap Send <script>"))
        assertNull(match("tap \$(rm)"))
    }

    @Test fun longPressByNameAndByNumber() {
        assertEquals(listOf("Photos"), (match("long press Photos") as DeviceMatch.ByName).names)
        assertEquals("long", (match("long press Photos") as DeviceMatch.ByName).verb)
        assertEquals("long" to 4, m.numbered("long press 4", listOf("en")))
        assertEquals("long" to 4, m.numbered("press and hold four", listOf("en")))
        assertEquals("double" to 7, m.numbered("double tap 7", listOf("en")))
        assertNull(m.numbered("double tap 777", listOf("en")))
        assertNull(m.numbered("tap 4", listOf("en")))
    }

    @Test fun aSwipeIsEightyFivePercentOfTheWidth() {
        assertEquals("scroll 180 320 306 0\n", lines("swipe left"))
        assertEquals("scroll 180 320 -306 0\n", lines("swipe right"))
        assertEquals("scroll 180 320 306 0\n", lines("next page"))
        assertEquals("scroll 180 320 -306 0\n", lines("previous page"))
    }

    @Test fun againRepeatsTheLastSwipeInsideTheWindowAndOnlyIfNoScrollCameAfterIt() {
        now = 1_000
        assertNotNull(match("swipe left"))
        now = 5_000
        assertEquals("scroll 180 320 306 0\n", lines("again"))
        assertNull("a scroll after the swipe is what again repeats", match("again", scrollAt = 6_000))
        now = 5_000 + REPEAT_WINDOW_MS + 1
        assertNull(match("again"))
    }

    @Test fun againWithoutASwipeIsNotTheirs() = assertNull(match("again"))

    @Test fun recentsNotificationsAndQuickSettings() {
        assertEquals("press recents\n", lines("recent apps"))
        assertEquals("press notifications\n", lines("show notifications"))
        assertEquals("press quicksettings\n", lines("quick settings"))
        assertEquals("press notifications\n", lines("pull down the notification shade"))
    }

    // ---- sound, media, torch (5.3) ----

    @Test fun volumeAndMute() {
        assertEquals("device volume up\n", lines("volume up"))
        assertEquals("device volume down\n", lines("turn it down"))
        assertEquals("device volume down 3\n", lines("volume down 3"))
        assertEquals("device volume up 2\n", lines("turn the volume up by two"))
        assertEquals("device volume set 40\n", lines("volume 40 percent"))
        assertEquals("device volume set 40\n", lines("volume 40%"))
        assertEquals("device volume set 50\n", lines("volume to half"))
        assertEquals("device volume mute\n", lines("mute"))
        assertEquals("device volume unmute\n", lines("unmute"))
    }

    @Test fun ringAndAlarmVolume() {
        assertEquals("device ring up\n", lines("ringer up"))
        assertEquals("device ring set 60\n", lines("ring volume 60 percent"))
        assertEquals("device alarmvolume down\n", lines("alarm volume down"))
        assertEquals("device alarmvolume set 30\n", lines("set the alarm volume to 30 percent"))
    }

    @Test fun mediaKeysAndTorch() {
        assertEquals("device media pause\n", lines("pause"))
        assertEquals("device media play\n", lines("resume"))
        assertEquals("device media next\n", lines("next song"))
        assertEquals("device media previous\n", lines("previous track"))
        assertEquals("device torch on\n", lines("turn on the flashlight"))
        assertEquals("device torch off\n", lines("torch off"))
    }

    @Test fun politeWordsAreDroppedAtBothEnds() {
        assertEquals("device volume up\n", lines("please volume up"))
        assertEquals("device volume up\n", lines("could you please turn the volume up please"))
        assertEquals("device media pause\n", lines("Pause."))
    }

    @Test fun aNumberOutsideZeroToOneHundredIsNotAVolume() {
        assertNull(match("volume 101 percent"))
        assertNull(match("volume 1000"))
        assertNull(match("volume down 1000"))
        assertEquals("device volume set 100\n", lines("volume 100 percent"))
        assertEquals("device volume set 0\n", lines("volume 0 percent"))
    }

    @Test fun aLongerSentenceIsNotAPhrase() {
        for (s in listOf("pause the music and open mail", "turn it up a bit", "volume up please open mail", "mute the call and then hang up", "next song then pause", "pause for a second"))
            assertNull(s, match(s))
    }

    @Test fun nextAndSkipAloneAreNotMediaKeys() {
        assertNull(match("next"))
        assertNull(match("skip"))
        assertNull(match("stop"))
        assertNull(match("play"))
    }

    // ---- they never take what the instant grammar means ----

    @Test fun noPhraseTheInstantGrammarMatchesIsAlsoADevicePhrase() {
        val words = listOf(
            "scroll", "down", "up", "page", "go", "back", "home", "open", "notes", "camera", "type", "hello", "press", "enter", "again", "more", "clear", "a", "little",
            "bit", "lot", "the", "app", "tap", "click", "send", "left", "right", "volume", "pause", "next", "3", "search", "tab", "delete", "recents", "swipe",
        )
        val rnd = Random(7)
        var both = 0
        repeat(6000) {
            val s = (0 until 1 + rnd.nextInt(4)).joinToString(" ") { words[rnd.nextInt(words.size)] }
            val i = InstantMatcher { now }.match(s, size, listOf("en"))
            val d = DeviceMatcher { now }.match(s, size, listOf("en"))
            // "open camera" is the one allowed overlap: the device phrase names the app label it would be, and the loop lets the app win when it exists (5.1)
            if (i != null && d != null && !(d is DeviceMatch.Lines && d.openLabel != null)) { both++; assertTrue("\"$s\" is both an instant command ($i) and a device phrase ($d)", false) }
        }
        assertEquals(0, both)
    }

    // ---- 5.1: no phrase, and no word-boundary prefix of one, is an early command or a stop or cancel word ----

    @Test fun noPhraseAndNoPrefixOfOneIsAnEarlyCommandAStopOrACancelWord() {
        val early = EarlyMatcher(InstantMatcher { now }, { size })
        val seen = HashSet<String>()
        for (e in grammar.entries) for (p in e.phrases) {
            val w = p.literalPrefix
            for (k in 1..w.size) {
                val prefix = w.subList(0, k).joinToString(" ")
                if (!seen.add(prefix)) continue
                // the whole phrase (or the part before its slot): a complete command of the early set, or a word that only ever ends something
                assertNull("\"$prefix\" is an early command", early.decide(prefix, listOf("en")))
                assertNull("\"$prefix\" is a stop or cancel word", SpokenControl.parse(prefix, listOf("en")))
                val n = NumberCommands.parse(prefix, listOf("en"))
                assertTrue("\"$prefix\" is a number command: $n", n == null)
            }
        }
        assertTrue(seen.size > 200)
    }

    @Test fun noPhraseOfOneActionIsAPhraseOfAnother() {
        val owner = HashMap<String, String>()
        for (e in grammar.entries) for (p in e.phrases) {
            val key = p.words.joinToString(" ")
            val prior = owner.put(key, e.id)
            assertTrue("\"$key\" is in both $prior and ${e.id}", prior == null)
        }
    }

    @Test fun everyPhraseOfTheGrammarMatchesItsOwnEntry() {
        var n = 0
        for (e in grammar.entries) for (p in e.phrases) {
            val say = p.words.joinToString(" ").replace("{n}", "40").replace("{text}", "Photos").replace("{place}", "Elm Street").replace("{digits}", "555 0100")
                .replace("{host}", "example dot org").replace("{address}", "pat at example dot org").replace("{time}", "7 30 in the morning").replace("{duration}", "10 minutes")
                .replace("{event}", "dentist tomorrow at 3 pm").replace("{contact}", "Sam 555 0100").replace("{target}", "Privacy").replace("{value}", "60").replace("{name}", "Seek bar")
            val got = DeviceMatcher { now }.match(say, size, listOf("en"))
            // "press {text}" and "tap {text}" overlap by design with "press and hold {text}": the longer phrase wins, and both are named by their own entry
            assertNotNull("\"$say\" (${e.id}) matched nothing", got)
            assertEquals("\"$say\"", e.id, got!!.id)
            n++
        }
        assertTrue(n > 200)
    }

    @Test fun theGrammarFileIsWellFormedAndEveryLanguageFileIsListed() {
        val dir = File(System.getProperty("updraft.repoRoot"), "shared/data/device-grammar")
        val files = dir.listFiles { f -> f.name.endsWith(".json") }!!.map { it.name.removeSuffix(".json") }.sorted()
        assertEquals(DeviceGrammars.languages.sorted(), files)
        for (e in grammar.entries) for (p in e.phrases) {
            assertTrue(e.id, p.words.isNotEmpty())
            assertTrue("a text slot must come last: ${p.words}", p.slot != DevicePhrase.Slot.TEXT || p.slotAt == p.words.size - 1)
        }
        // every line the grammar can write parses with the native grammar (checked end to end in DeviceVerbTest and the agent tests)
        val raw = Json.parseToJsonElement(SharedData.text("device-grammar/en.json")).jsonObject
        assertEquals("en", raw["lang"]!!.jsonPrimitive.content)
        assertTrue(raw["entries"]!!.jsonArray.size > 25)
        assertEquals(fold("Tap"), "tap")
    }

    @Test fun aLanguageWithoutAFileHasNoDevicePhrasesButEnglishIsStillTried() {
        assertEquals("device volume up\n", (m.match("volume up", size, listOf("de")) as DeviceMatch.Lines).text)
        assertNull(m.match("lauter", size, listOf("de")))
    }

    @Test fun aNumberCommandIsNeverEarly() {
        // "long press 4" is the label session's; the early matcher must not know it either
        assertNull(EarlyMatcher(InstantMatcher { now }, { size }).decide("long press 4", listOf("en")))
        assertNull(NumberCommands.parse("long press 4", listOf("en")).takeIf { it is NumberCommand.Click })
    }

    // ---- a table of what people say (each row is one phrase test) ----

    @Test fun theTableOfPhrases() {
        val table = listOf(
            "volume up" to "device volume up", "Volume Up" to "device volume up", "turn the volume up" to "device volume up", "turn it up" to "device volume up",
            "louder" to "device volume up", "raise the volume" to "device volume up", "increase the volume" to "device volume up", "make it louder" to "device volume up",
            "volume down" to "device volume down", "turn the volume down" to "device volume down", "turn it down" to "device volume down", "quieter" to "device volume down",
            "lower the volume" to "device volume down", "decrease the volume" to "device volume down", "softer" to "device volume down",
            "volume up 5" to "device volume up 5", "volume up by two" to "device volume up 2", "volume down 15" to "device volume down 15", "lower the volume by 4" to "device volume down 4",
            "volume 70 percent" to "device volume set 70", "volume 70" to "device volume set 70", "set the volume to 20 percent" to "device volume set 20", "set volume to 90" to "device volume set 90",
            "volume to half" to "device volume set 50", "full volume" to "device volume set 100", "maximum volume" to "device volume set 100", "volume 5%" to "device volume set 5",
            "mute" to "device volume mute", "mute the sound" to "device volume mute", "unmute" to "device volume unmute", "unmute the music" to "device volume unmute",
            "ringer up" to "device ring up", "ringer down" to "device ring down", "ring volume 30 percent" to "device ring set 30", "set the ringer volume to 80 percent" to "device ring set 80",
            "lower the ringer volume" to "device ring down", "alarm volume up" to "device alarmvolume up", "alarm volume down" to "device alarmvolume down",
            "alarm volume 50 percent" to "device alarmvolume set 50", "pause" to "device media pause", "pause the music" to "device media pause", "pause playback" to "device media pause",
            "resume" to "device media play", "resume playback" to "device media play", "unpause" to "device media play", "play the music" to "device media play",
            "next song" to "device media next", "next track" to "device media next", "skip this song" to "device media next", "previous song" to "device media previous",
            "previous track" to "device media previous", "last song" to "device media previous", "play pause" to "device media toggle",
            "flashlight on" to "device torch on", "torch on" to "device torch on", "turn on the flashlight" to "device torch on", "turn the torch on" to "device torch on",
            "flashlight off" to "device torch off", "torch off" to "device torch off", "turn off the flashlight" to "device torch off", "switch off the torch" to "device torch off",
            "recent apps" to "press recents", "recents" to "press recents", "show the recent apps" to "press recents", "app switcher" to "press recents",
            "show notifications" to "press notifications", "notifications" to "press notifications", "pull down the notification shade" to "press notifications",
            "quick settings" to "press quicksettings", "show quick settings" to "press quicksettings", "pull down the quick settings" to "press quicksettings",
        )
        assertTrue(table.size >= 60)
        for ((said, line) in table) assertEquals(said, line + "\n", lines(said))
    }

    @Test fun theTableOfSentencesThatAreNotPhrases() {
        val not = listOf(
            "turn it up to eleven", "volume up and down", "what is the volume", "the volume is too loud", "pause it for a minute", "mute the call", "next", "skip", "play", "stop", "resume the download",
            "turn off the screen", "turn on the light", "flashlight", "torch", "ringer", "alarm", "recent", "notification", "quick", "settings", "volume", "set the volume", "volume set 50",
            "volume up by", "volume 40 percent please call mum", "show", "swipe", "swipe up", "swipe left and right", "next page of the book please", "tap", "click", "tap and hold", "long press",
        )
        for (s in not) assertNull(s, match(s))
    }
}
