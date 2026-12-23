package dev.updraft.core.act

import dev.updraft.core.commands.LineParser
import dev.updraft.core.commands.ParseError
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.Bounds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The verbs of 4.4: node actions first, gestures for points and as the fallback, global actions, text, keys and `open`. */
class HandsActionsTest {
    private fun rig(start: String = "messenger-chat") = ActRig(start)

    @Test fun tapByNumberClicksTheNodeAndTouchesNothingElse() = runBlocking {
        val r = rig()
        val res = r.run("tap #5")
        assertTrue(res.text, res.ok)
        assertEquals(listOf(NodeAction.CLICK), r.nodeActions().map { it.action })
        assertEquals(1, r.log.size)
    }

    @Test fun tapByNameResolvesTheLiveRowAndClicks() = runBlocking {
        val r = rig()
        assertTrue(r.run("tap \"Attach\"").ok)
        assertEquals(listOf(NodeAction.CLICK), r.nodeActions().map { it.action })
    }

    @Test fun aFailedNodeClickFallsBackToATapAtTheMiddleOfTheNode() = runBlocking {
        val r = rig()
        r.node("Attach")!!.allow = { false }
        val res = r.run("tap #5")
        assertTrue(res.text, res.ok)
        assertEquals(Acted.Tap(80, 2140), r.log.all.last())
    }

    @Test fun aTapAtAPointIsAGestureOnly() = runBlocking {
        val r = rig("calculator")
        val res = r.run("tap 300 1000")
        assertTrue(res.text, res.ok)
        assertEquals(listOf<Acted>(Acted.Tap(300, 1000)), r.log.all)
    }

    @Test fun aDoubleTapIsTwoTapsOfTheGestureSeam() = runBlocking {
        val r = rig("calculator")
        assertTrue(r.run("double #1").ok)
        assertEquals(listOf<Acted>(Acted.DoubleTap(120, 1000)), r.log.all)
    }

    @Test fun aLongPressOnAnElementUsesTheNodeActionThenThePressGesture() = runBlocking {
        val r = rig("calculator")
        assertTrue(r.run("long #1").ok)
        // The recorded button is only clickable, so there is no long-clickable ancestor: the 600 ms press is the fallback.
        assertEquals(Acted.Press(120, 1000, 600), r.log.all.last())
    }

    @Test fun aLongPressAtAPointIsA600MsPress() = runBlocking {
        val r = rig("calculator")
        assertTrue(r.run("long 300 1000").ok)
        assertEquals(listOf<Acted>(Acted.Press(300, 1000, 600)), r.log.all)
    }

    @Test fun aDragIsA250MsSwipe() = runBlocking {
        val r = rig("calculator")
        assertTrue(r.run("drag 100 1000 400 1000").ok)
        assertEquals(listOf<Acted>(Acted.Swipe(100, 1000, 400, 1000, 250)), r.log.all)
    }

    @Test fun scrollingInsideAScrollableRowIsANodeAction() = runBlocking {
        val r = rig()
        val res = r.run("scroll down")
        assertTrue(res.text, res.ok)
        assertEquals(listOf(NodeAction.SCROLL_DOWN), r.nodeActions().map { it.action })
    }

    @Test fun scrollingWhereNothingScrollsIsASwipeTheOtherWay() = runBlocking {
        val r = rig("calculator")
        assertTrue(r.run("scroll down").ok)
        val s = r.log.all.single() as Acted.Swipe
        assertEquals(540, s.x1)
        assertTrue("the finger moves up to scroll down", s.y2 < s.y1)
    }

    @Test fun typeIntoAFieldSetsTheTextOfTheNode() = runBlocking {
        val r = rig()
        val res = r.run("type #6 \"hello\"")
        assertTrue(res.text, res.ok)
        val a = r.nodeActions().single()
        assertEquals(NodeAction.SET_TEXT, a.action)
        assertTrue(a.arg!!.endsWith("hello"))
    }

    @Test fun typeWithoutAnElementGoesToTheFocusedField() = runBlocking {
        val r = rig("mail-compose")
        assertTrue(r.run("type \"thanks\"").ok)
        val a = r.nodeActions().single()
        assertEquals(NodeAction.SET_TEXT, a.action)
        assertEquals("Compose email", (a.node as dev.updraft.core.screen.FakeUiNode).let { it.desc ?: it.hint ?: it.text })
    }

    @Test fun aLineBreakInTheTextPressesEnterBetweenTheParts() = runBlocking {
        val r = rig("mail-compose")
        assertTrue(r.run("type \"a\\nb\"").ok)
        assertEquals(listOf(NodeAction.SET_TEXT, NodeAction.IME_ENTER, NodeAction.SET_TEXT), r.nodeActions().map { it.action })
    }

    @Test fun typingIntoSomethingThatIsNotAFieldIsRefused() = runBlocking {
        val r = rig()
        val res = r.run("type #1 \"x\"")
        assertFalse(res.ok)
        assertTrue(r.nothingActed())
    }

    @Test fun aFailedSetTextFallsBackToTheInputMethod() = runBlocking {
        val r = rig("mail-compose")
        r.node("Compose email")?.allow = { it != NodeAction.SET_TEXT }
        val res = r.run("type \"x\"")
        assertTrue(res.text, res.ok)
        assertTrue(r.log.all.any { it is Acted.Commit && it.text == "x" })
    }

    @Test fun globalKeysGoThroughTheGlobalSeam() = runBlocking {
        for ((key, g) in listOf("back" to GlobalAction.BACK, "home" to GlobalAction.HOME, "recents" to GlobalAction.RECENTS, "notifications" to GlobalAction.NOTIFICATIONS, "quicksettings" to GlobalAction.QUICK_SETTINGS)) {
            val r = rig()
            assertTrue(key, r.run("press $key").ok)
            assertEquals(key, listOf<Acted>(Acted.Global(g)), r.log.all)
        }
    }

    @Test fun pressEnterIsAnImeEnterOnTheFocusedNode() = runBlocking {
        val r = rig("mail-compose")
        assertTrue(r.run("press enter").ok)
        assertEquals(listOf(NodeAction.IME_ENTER), r.nodeActions().map { it.action })
    }

    @Test fun editingKeysGoThroughTheInputMethod() = runBlocking {
        val r = rig("mail-compose")
        assertTrue(r.run("press backspace").ok)
        assertEquals(listOf<Acted>(Acted.Key("backspace")), r.log.all)
    }

    @Test fun editingKeysAreRefusedWithAClearMessageBelowApi33() = runBlocking {
        val r = rig("mail-compose")
        r.rec.inputAvailable = false
        val res = r.run("press backspace")
        assertFalse(res.ok)
        assertTrue(res.text, res.text.contains("Android 13"))
        assertTrue(r.nothingActed())
    }

    @Test fun focusOnAFieldFocusesThenClicksIt() = runBlocking {
        val r = rig()
        assertTrue(r.run("focus #6").ok)
        assertEquals(NodeAction.FOCUS, r.nodeActions().first().action)
        assertTrue(r.nodeActions().any { it.action == NodeAction.CLICK })
    }

    @Test fun openStartsTheLaunchActivityOfThePackageTheRegistryNamed() = runBlocking {
        val r = rig("launcher-home")
        assertTrue(r.run("open \"Mail\"").ok)
        assertEquals(listOf<Acted>(Acted.Launch("com.example.mail")), r.log.all)
    }

    @Test fun openTakesALabelOnlyNeverAPackageAnIntentOrAUrl() = runBlocking {
        for (name in listOf("com.example.mail", "intent:#Intent;action=android.intent.action.VIEW;end", "https://example.com", "mailto:a@b.c", "../../x")) {
            val r = rig("launcher-home")
            val res = r.run("open \"$name\"")
            assertFalse(name, res.ok)
            assertTrue(name, r.nothingActed())
        }
    }

    @Test fun openHomeIsTheHomeAction() = runBlocking {
        val r = rig()
        assertTrue(r.run("open \"Home\"").ok)
        assertEquals(listOf<Acted>(Acted.Global(GlobalAction.HOME)), r.log.all)
    }

    @Test fun openAnAppThatIsNotSwitchedOnIsRefusedByTheHandsToo() = runBlocking {
        val r = rig("launcher-home")
        val res = r.run("open \"Game\"")
        assertFalse(res.ok)
        assertTrue(r.nothingActed())
    }

    @Test fun thereIsNoKeyThatLocksPowersOffOrTakesAScreenshot() {
        // Five a `press` can reach; five only a `device` line reaches (the person's own words); no power dialog and no screenshot, ever (C-5).
        assertEquals(setOf("BACK", "HOME", "RECENTS", "NOTIFICATIONS", "QUICK_SETTINGS"), GlobalAction.entries.filter { !it.device }.map { it.name }.toSet())
        assertEquals(setOf("DISMISS_SHADE", "ALL_APPS", "SPLIT_SCREEN", "LOCK_SCREEN", "HEADSET_HOOK"), GlobalAction.entries.filter { it.device }.map { it.name }.toSet())
        assertTrue(GlobalAction.entries.none { it.name.contains("POWER") || it.name.contains("SCREENSHOT") })
        val s = ActRig("messenger-chat").reader.read().screen
        for (k in listOf("lock", "power", "screenshot", "poweroff", "lockscreen")) {
            val p = LineParser(ParseOptions(s.elements, Bounds(s.width, s.height), true))
            val out = p.feed("press $k\n") + p.flush()
            assertTrue(k, out.single() is ParseError)
        }
    }

    @Test fun noNodeActionTouchesTheClipboard() {
        // phase C6a and C7 added the selection, the cursor move and the slider value: none of them is the clipboard (A8, C-6)
        assertEquals(
            setOf("CLICK", "LONG_CLICK", "FOCUS", "SET_TEXT", "SET_SELECTION", "MOVE_GRANULARITY", "SET_PROGRESS", "SCROLL_FORWARD", "SCROLL_BACKWARD", "SCROLL_UP", "SCROLL_DOWN", "SCROLL_LEFT", "SCROLL_RIGHT", "IME_ENTER"),
            NodeAction.entries.map { it.name }.toSet(),
        )
        assertTrue(NodeAction.entries.none { n -> listOf("COPY", "CUT", "PASTE", "CLIP").any { it in n.name } })
    }

    @Test fun aCoveredRowIsNeverClickedOrPressed() = runBlocking {
        val r = rig("messenger-foreign-overlay")
        val res = r.run("tap #7")
        assertFalse(res.ok)
        assertEquals(AccessibilityHands.OBSCURED, res.text)
        assertTrue(r.nothingActed())
    }

    @Test fun aCoveredRowIsNotFocusedOrLongPressedEither() = runBlocking {
        val r = rig("messenger-chat-keyboard-up")
        assertFalse(r.run("focus #6").ok)
        assertFalse(r.run("long #7").ok)
        assertFalse(r.run("double #5").ok)
        assertTrue(r.nothingActed())
    }

    @Test fun aTapAtAPointUnderAForeignOverlayIsRefused() = runBlocking {
        val r = rig("messenger-foreign-overlay")
        val res = r.run("tap 960 2140")
        assertFalse(res.ok)
        assertNull(r.log.all.firstOrNull { it is Acted.Tap })
    }
}
