package dev.updraft.core.overlay

import dev.updraft.core.commands.Element
import dev.updraft.core.driver.Screen
import dev.updraft.core.screen.ScreenFx
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/NATIVE-APPS-SPEC.md 4.5: badges 1 to K in reading order, "click N" finds the row again or renumbers. */
class LabelSessionTest {
    private fun row(id: Int, role: String, name: String, x: Int, y: Int, w: Int = 100, h: Int = 60, vararg extra: Pair<String, Any>): Element =
        Element.of(id, name, role, x, y, w, h, extra.associate { it.first to (if (it.second is Boolean) JsonPrimitive(it.second as Boolean) else JsonPrimitive(it.second.toString())) })

    private fun screen(vararg rows: Element, app: String = "com.example.chat", blocked: Boolean = false) =
        Screen(app = app, appId = app, elements = rows.toList(), blocked = blocked)

    private val home = ScreenFx.read("launcher-home")
    private val chat = ScreenFx.read("messenger-chat")

    @Test fun badgesAreNumberedOneToKInReadingOrder() {
        val s = screen(row(1, "button", "C", 600, 400), row(2, "button", "A", 100, 100), row(3, "button", "B", 300, 100), row(4, "button", "D", 100, 700))
        val l = LabelSession.of(s)!!
        assertEquals(listOf("A", "B", "C", "D"), l.badges.map { b -> s.elements.first { it.id == b.rowId }.name })
        assertEquals(listOf(1, 2, 3, 4), l.badges.map { it.n })
    }

    @Test fun rowsOnTheSameLineGoLeftToRightWhateverTheirTopsAreWithinABand() {
        val s = screen(row(1, "button", "right", 500, 104), row(2, "button", "left", 50, 110), row(3, "button", "below", 50, 300))
        assertEquals(listOf("left", "right", "below"), LabelSession.of(s)!!.badges.map { b -> s.elements.first { it.id == b.rowId }.name })
    }

    @Test fun inARightToLeftLanguageALineReadsFromTheRight() {
        val s = screen(row(1, "button", "left", 50, 100), row(2, "button", "right", 500, 100))
        assertEquals(listOf("right", "left"), LabelSession.of(s, rtl = true)!!.badges.map { b -> s.elements.first { it.id == b.rowId }.name })
    }

    @Test fun theCoordinatesStayLeftToRightPixelsInARightToLeftLanguage() {
        val s = screen(row(1, "button", "a", 50, 100, 120, 70))
        val b = LabelSession.of(s, rtl = true)!!.badge(1)!!
        assertEquals(listOf(50, 100, 120, 70), listOf(b.x, b.y, b.w, b.h))
    }

    @Test fun onlyActionableRowsGetABadge() {
        val s = screen(row(1, "text", "title", 0, 0), row(2, "button", "ok", 0, 100), row(3, "list", "", 0, 200), row(4, "textfield", "to", 0, 300), row(5, "heading", "h", 0, 400))
        assertEquals(listOf(2, 4), LabelSession.of(s)!!.badges.map { it.rowId })
    }

    @Test fun coveredAndDisabledRowsGetNoBadge() {
        val s = screen(
            row(1, "button", "a", 0, 0), row(2, "button", "b", 0, 100, extra = arrayOf("covered" to true)), row(3, "button", "c", 0, 200),
            row(4, "button", "d", 0, 300, extra = arrayOf("disabled" to true)),
        )
        assertEquals(listOf(1, 3), LabelSession.of(s)!!.badges.map { it.rowId })
    }

    @Test fun aRowWhoseNameTheModelMayNotReadStillGetsABadgeTheNameStaysHidden() {
        val s = screen(row(1, "button", "[hidden]", 0, 0, extra = arrayOf("hidden" to true, "sens" to true)))
        val l = LabelSession.of(s)!!
        assertEquals(1, l.size)
        assertEquals("tap #1", (l.resolve(1, s) as LabelResolution.Row).line)
    }

    @Test fun aRowWithNoSizeGetsNoBadge() = assertNull(LabelSession.of(screen(row(1, "button", "a", 0, 0, 0, 0))))

    @Test fun atMost99BadgesAreDrawn() {
        val s = screen(*Array(120) { row(it + 1, "button", "b$it", 0, it * 20) })
        assertEquals(99, LabelSession.of(s)!!.size)
    }

    @Test fun aScreenThatIsNotReadHasNoSession() {
        assertNull(LabelSession.of(screen(blocked = true)))
        assertNull(LabelSession.of(Screen()))
    }

    @Test fun aScreenWithNothingToTapHasNoSession() = assertNull(LabelSession.of(screen(row(1, "text", "hello", 0, 0))))

    @Test fun theLauncherIsNumberedByItsIcons() {
        val l = LabelSession.of(home)!!
        assertEquals(10, l.size)
        assertEquals("Chat", home.elements.first { it.id == l.badge(1)!!.rowId }.name)
    }

    @Test fun clickFindsTheSameRowAgainUnderANewId() {
        val s = screen(row(1, "button", "A", 100, 100), row(2, "button", "B", 300, 100))
        val l = LabelSession.of(s)!!
        val later = screen(row(7, "button", "B", 300, 100), row(8, "button", "A", 100, 100))
        assertEquals(LabelResolution.Row("tap #8", 8), l.resolve(1, later))
        assertEquals(LabelResolution.Row("tap #7", 7), l.resolve(2, later))
    }

    @Test fun aRowThatMovedMeansTheScreenChanged() {
        val l = LabelSession.of(screen(row(1, "button", "A", 100, 100)))!!
        val r = l.resolve(1, screen(row(1, "button", "A", 100, 400)))
        assertTrue(r is LabelResolution.Stale)
        assertEquals(1, (r as LabelResolution.Stale).renumbered!!.size)
    }

    @Test fun aRowWhoseNameChangedMeansTheScreenChanged() {
        val l = LabelSession.of(screen(row(1, "button", "Send", 100, 100)))!!
        assertTrue(l.resolve(1, screen(row(1, "button", "Delete", 100, 100))) is LabelResolution.Stale)
    }

    @Test fun aRowThatIsGoneMeansTheScreenChanged() {
        val l = LabelSession.of(screen(row(1, "button", "A", 100, 100)))!!
        val r = l.resolve(1, screen(row(1, "button", "Z", 0, 0)))
        assertTrue(r is LabelResolution.Stale)
    }

    @Test fun anotherAppInFrontMeansTheScreenChanged() {
        val l = LabelSession.of(screen(row(1, "button", "A", 100, 100)))!!
        assertTrue(l.resolve(1, screen(row(1, "button", "A", 100, 100), app = "com.example.mail")) is LabelResolution.Stale)
    }

    @Test fun twoRowsThatLookAlikeInTheSamePlaceAreNotGuessedBetween() {
        val l = LabelSession.of(screen(row(1, "button", "A", 100, 100)))!!
        assertTrue(l.resolve(1, screen(row(1, "button", "A", 100, 100), row(2, "button", "A", 102, 101))) is LabelResolution.Stale)
    }

    @Test fun aNumberThatWasNeverDrawnIsUnknown() {
        val l = LabelSession.of(screen(row(1, "button", "A", 100, 100)))!!
        assertEquals(LabelResolution.Unknown(5), l.resolve(5, screen(row(1, "button", "A", 100, 100))))
        assertEquals(LabelResolution.Unknown(0), l.resolve(0, screen(row(1, "button", "A", 100, 100))))
    }

    @Test fun aStaleAnswerRenumbersFromTheTableOfNow() {
        val l = LabelSession.of(screen(row(1, "button", "A", 100, 100)))!!
        val now = screen(row(1, "button", "X", 0, 0), row(2, "button", "Y", 0, 200))
        val r = l.resolve(1, now) as LabelResolution.Stale
        assertEquals(listOf(1, 2), r.renumbered!!.badges.map { it.n })
    }

    @Test fun theMessengerSendButtonIsFoundAgainOnTheRecordedScreen() {
        val l = LabelSession.of(chat)!!
        val send = chat.elements.first { it.name == "Send" }
        val n = l.badges.first { it.rowId == send.id }.n
        assertEquals("tap #${send.id}", (l.resolve(n, chat) as LabelResolution.Row).line)
    }
}
