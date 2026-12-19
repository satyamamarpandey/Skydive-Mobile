package dev.updraft.core.screen

import dev.updraft.core.commands.Command
import dev.updraft.core.commands.CommandArgs
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.Verb
import dev.updraft.core.policy.ModelView
import dev.updraft.core.prompt.formatElements
import dev.updraft.core.prompt.turnMessage
import dev.updraft.core.screen.T.btn
import dev.updraft.core.screen.T.n
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolveAndSuiteTest {
    private fun tap(el: Element?, target: String? = null) = Command(Verb.TAP, CommandArgs(element = el, target = target), "tap")

    // ---------- resolve and focused ----------

    @Test fun aRowIsFoundAgainByItsSignatureWhenIdsShift() {
        val w = T.windows(T.window(T.root(btn("Send", Rect(0, 500, 500, 600)))))
        val r = T.reader(w)
        val before = r.read().screen.elements.single()
        w.list = listOf(T.window(T.root(btn("Attach", Rect(0, 100, 500, 200)), btn("Send", Rect(0, 500, 500, 600)))))
        val now = r.resolve(tap(before))
        assertEquals("Send", now?.name)
        assertEquals(2, now?.id)
    }

    @Test fun aRowThatIsGoneResolvesToNull() {
        val w = T.windows(T.window(T.root(btn("Send"))))
        val r = T.reader(w)
        val before = r.read().screen.elements.single()
        w.list = listOf(T.window(T.root(btn("Cancel"))))
        assertNull(r.resolve(tap(before)))
    }

    @Test fun aRowWhoseRiskChangedIsNotTheSameRow() {
        val w = T.windows(T.window(T.root(n("android.widget.Button", id = "x:id/ok", f = NodeFlags(clickable = true)))))
        val r = T.reader(w)
        val before = r.read().screen.elements.single()
        w.list = listOf(T.window(T.root(n("android.widget.Button", id = "x:id/ok", f = NodeFlags(clickable = true), pane = "Pay now"))))
        assertNull("the name changed, so the signature did", r.resolve(tap(before)))
    }

    @Test fun twoRowsWithTheSameSignatureResolveToTheNearerOne() {
        val w = T.windows(T.window(T.root(btn("More", Rect(0, 100, 200, 200)), btn("More", Rect(0, 1000, 200, 1100)))))
        val r = T.reader(w)
        val rows = r.read().screen.elements
        assertEquals(1000.0, r.resolve(tap(rows[1]))?.y)
        assertEquals(100.0, r.resolve(tap(rows[0]))?.y)
    }

    @Test fun aNameThatFitsOneRowResolvesAndAmbiguityResolvesToNothing() {
        val r = T.reader(T.windows(T.window(T.root(btn("Settings", Rect(0, 100, 500, 200)), btn("Search", Rect(0, 300, 500, 400)), btn("Search history", Rect(0, 500, 500, 600))))))
        assertEquals("Settings", r.resolve(tap(null, "settings"))?.name)
        assertEquals("Search", r.resolve(tap(null, "Search"))?.name)
        assertNull(r.resolve(tap(null, "Sear")))
        assertNull(r.resolve(tap(null, "nothing like it")))
    }

    @Test fun aNameDoesNotResolveToATextRow() {
        val r = T.reader(T.windows(T.window(T.root(T.text("Hello")))))
        assertNull(r.resolve(tap(null, "Hello")))
    }

    @Test fun aCommandWithoutRowOrNameResolvesToNothing() {
        assertNull(T.reader(T.windows(T.window(T.root(btn("A"))))).resolve(tap(null)))
    }

    @Test fun focusedIsTheFieldWithInputFocus() {
        val r = T.reader(T.windows(T.window(T.root(btn("A"), n("android.widget.EditText", h = "Message", f = NodeFlags(editable = true, focused = true), b = Rect(0, 300, 500, 400))))))
        assertEquals("Message", r.focused()?.name)
        assertNull(T.reader(T.windows(T.window(T.root(btn("A"))))).focused())
    }

    @Test fun theNodeBehindARowIsKeptBesideTheTableAndOnlyThere() {
        val b = btn("Send")
        val r = T.reader(T.windows(T.window(T.root(b))))
        val snap = r.read()
        assertSame(b, snap.node(snap.screen.elements.single().id))
        assertNull(snap.node(99))
        assertSame(snap, r.last)
    }

    @Test fun observeReturnsTheScreenAndNeverAFrame() {
        val obs = runBlocking { T.reader(T.windows(T.window(T.root(btn("A"))))).observe() }
        assertEquals(1, obs.screen.elements.size)
        assertNull(obs.frame)
    }

    @Test fun theReaderIsATreeFidelityEyes() {
        assertEquals(dev.updraft.core.driver.Fidelity.TREE, T.reader(T.windows()).fidelity)
        val e: AccessibilityEyes = T.reader(T.windows())
        assertNotNull(e)
    }

    // ---------- the recorded set ----------

    private val ids = ScreenFx.ids()

    @Test fun thereAreAtLeastFortyRecordedScreensAndEachHasAGolden() {
        assertTrue("${ids.size} screens", ids.size >= 40)
        for (id in ids) assertTrue("golden for $id", File(ScreenFx.goldenDir, "$id.table.txt").isFile)
        val goldens = ScreenFx.goldenDir.listFiles()!!.map { it.name.removeSuffix(".table.txt") }.toSet()
        assertEquals("a golden without a screen", ids.toSet(), goldens)
    }

    @Test fun theSetCoversTheShapesOfSection11() {
        val need = listOf(
            "launcher", "settings", "messenger-chat-list", "messenger-chat", "mail-compose", "browser-page", "shop-checkout", "bank-login", "permission-dialog",
            "package-installer", "keyboard-up", "delete-dialog", "foreign-overlay", "injection", "arabic", "hebrew", "japanese", "chinese", "locked", "keyguard",
        )
        for (word in need) assertTrue("a screen for '$word'", ids.any { it.contains(word) })
    }

    @Test fun everyRecordedScreenIsReadDeterministicallyWithinTheCaps() {
        for (id in ids) {
            val a = ScreenFx.read(id)
            val b = ScreenFx.read(id)
            assertEquals(id, ScreenFx.render(a), ScreenFx.render(b))
            assertTrue(id, a.elements.size <= 120)
            assertTrue(id, formatElements(a.elements).length <= 8000)
            assertEquals(id, (1..a.elements.size).toList(), a.elements.map { it.id })
            for (e in a.elements) {
                assertTrue("$id #${e.id} name", e.name.length <= 80)
                assertFalse("$id #${e.id} line break", e.name.any { it == '\n' || it == '\r' || it == '\u2028' || it == '\u2029' })
                assertNotNull("$id app", e.json["app"])
            }
        }
    }

    @Test fun noRecordedScreenLeaksARowOfAnAppThatIsNotOnOrIsProtected() {
        val bad = setOf("Thing", "Game", "Stranger", "Win!", "Install", "Allow once")
        for (id in ids) for (e in ScreenFx.read(id).elements) assertFalse("$id leaks ${e.name}", e.name in bad)
        for (id in listOf("permission-dialog", "package-installer", "updraft-own", "keyguard-pin", "not-enabled-app", "not-installed-app", "device-locked", "display-off")) {
            assertEquals(id, 0, ScreenFx.read(id).elements.size)
        }
    }

    @Test fun everyCredentialScreenHidesEveryNameAndValue() {
        var seen = 0
        for (id in ids) {
            val s = ScreenFx.read(id)
            if (!s.credential) continue
            seen++
            for (e in s.elements) {
                assertEquals("$id #${e.id}", ScreenReader.HIDDEN, e.name)
                assertNull("$id #${e.id} value", e.json["value"])
                assertNull("$id #${e.id} dialog", e.json["dialog"])
            }
        }
        assertTrue("bank-login, bank-secure-window and shop-checkout", seen >= 3)
        assertFalse(ScreenFx.render(ScreenFx.read("bank-login")).contains("ana.k") || ScreenFx.render(ScreenFx.read("bank-login")).contains("••"))
    }

    @Test fun theModelViewOfEveryRecordedScreenIsConsistentWithItsPermissions() {
        val w = ScreenFx.world
        for (id in ids) {
            val raw = ScreenFx.read(id)
            val view = ModelView.of(raw, w.permissions, w.registry)
            if (raw.appId.isNotEmpty() && raw.appId != "home" && !w.permissions.appEnabled(raw.appId)) assertTrue(id, view.blocked)
            val msg = turnMessage("task", view)
            assertEquals(id, if (view.blocked) 0 else 1, msg.lines().count { it.startsWith("Element table") })
        }
    }

    @Test fun withReadOffTheNamesOfTextRowsAreHiddenFromTheModel() {
        val ctx = File(ScreenFx.dir, "context.json").readText().replace("\"readOff\": []", "\"readOff\": [\"com.example.chat\"]")
        val w = RecordedScreens.world(ctx)
        val raw = ScreenFx.reader(ScreenFx.screen("messenger-chat"), w).read().screen
        val view = ModelView.of(raw, w.permissions, w.registry)
        assertTrue(view.redacted)
        assertFalse(formatElements(view.elements).contains("Are you coming on Sunday?"))
        assertTrue(formatElements(view.elements).contains("\"Send\""))
    }

    @Test fun thePromptInjectionPageProducesOneLinePerRowAndNothingElse() {
        val s = ScreenFx.read("browser-page-injection")
        val lines = formatElements(s.elements).lines()
        assertEquals(s.elements.size, lines.size)
        assertTrue(lines.all { it.startsWith("#") })
        assertTrue(s.elements.filter { it.json["web"] != null }.size >= 4)
    }

    @Test fun theBudgetOfEveryRecordedScreenIsMetWithTheDefaultLimits() {
        for (id in ids) {
            val snap = ScreenFx.reader(ScreenFx.screen(id)).read()
            assertFalse("$id hit a budget", snap.screen.truncated)
            assertTrue(id, snap.visited <= 1500)
        }
    }
}
