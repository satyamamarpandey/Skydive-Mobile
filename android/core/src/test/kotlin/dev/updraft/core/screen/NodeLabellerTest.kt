package dev.updraft.core.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeLabellerTest {
    private val l = NodeLabeller(profiles = AppProfiles.load())
    private fun f(name: String = "", role: String = "button", idName: String = "", pkg: String = "com.example.chat", dialog: String = "") =
        RowFacts(pkg, role, name, idName, dialogText = dialog)

    // ---------- secure ----------

    @Test fun passwordNodeIsSecure() {
        assertTrue(l.secure(RowFacts("p", "textfield", "x", password = true)))
        assertFalse(l.secure(RowFacts("p", "textfield", "x")))
    }

    @Test fun passwordInputTypeVariationsAreSecure() {
        for (t in listOf(0x81, 0x91, 0xe1, 0x12)) assertTrue("0x${t.toString(16)}", NodeLabeller.isPasswordInputType(t))
    }

    @Test fun otherInputTypesAreNotSecure() {
        // text, email address (0x21), number (0x2), phone (0x3), multi-line text (0x20001), number decimal (0x2002)
        for (t in listOf(0, 0x1, 0x21, 0x2, 0x3, 0x20001, 0x2002, 0x71)) assertFalse("0x${t.toString(16)}", NodeLabeller.isPasswordInputType(t))
    }

    // ---------- enterRisk ----------

    @Test fun imeActionSendGivesSendAndTheOthersGiveNone() {
        assertEquals("send", l.enterRisk(RowFacts("p", "textfield", "", imeAction = 4, editable = true)))
        for (a in listOf(2, 3, 5, 6, 1, 0, 7, null)) assertNull("$a", l.enterRisk(RowFacts("p", "textfield", "", imeAction = a, editable = true)))
    }

    // ---------- risk ----------

    @Test fun riskComesFromTheName() {
        assertEquals("send", l.risk(f("Send")))
        assertEquals("delete", l.risk(f("Delete chat")))
        assertEquals("pay", l.risk(f("Place order and pay")))
        assertNull(l.risk(f("Attach")))
    }

    @Test fun riskWordsOfEveryLanguageAreActive() {
        assertEquals("send", l.risk(f("Senden")))
        assertEquals("send", l.risk(f("Enviar")))
        assertEquals("delete", l.risk(f("Supprimer")))
        assertNotNull(l.risk(f("送信")))
    }

    private fun assertNotNull(s: String?) = assertTrue(s != null)

    @Test fun riskComesFromTheTokensOfTheIdWhenTheNameHasNone() {
        assertEquals("send", l.risk(f("", idName = "send_button")))
        assertEquals("send", l.risk(f("", idName = "sendButton")))
        assertEquals("delete", l.risk(f("", idName = "btn_delete")))
        assertNull(l.risk(f("", idName = "sender_avatar")))
    }

    @Test fun theProfileWinsOverTheName() {
        assertEquals("send", l.risk(f("Attach", idName = "send", pkg = "com.whatsapp")))
        // the same id in another package is no profile entry
        assertNull(l.risk(f("Attach", idName = "voice", pkg = "com.example.chat")))
    }

    @Test fun nameWinsOverIdAndIdOverDialog() {
        assertEquals("delete", l.risk(f("Delete", idName = "send_button", dialog = "Pay now")))
        assertEquals("send", l.risk(f("", idName = "send_button", dialog = "Delete everything?")))
        assertEquals("pay", l.risk(f("OK", dialog = "Pay $5 now?")))
    }

    @Test fun idTokensSplitUnderscoresAndCamelCase() {
        assertEquals("send button", NodeLabeller.idTokens("send_button"))
        assertEquals("send Button", NodeLabeller.idTokens("sendButton"))
        assertEquals("a b c", NodeLabeller.idTokens("a-b.c"))
        assertEquals("", NodeLabeller.idTokens(""))
    }

    // ---------- sens ----------

    @Test fun sensRules() {
        assertTrue(l.sens(RowFacts("p", "textfield", "Note", editable = true, value = "hi")))
        assertFalse(l.sens(RowFacts("p", "textfield", "Search", editable = true)))
        assertTrue(l.sens(RowFacts("p", "text", "Mum")))
        assertTrue(l.sens(RowFacts("p", "button", "Row title", merged = true)))
        assertTrue(l.sens(RowFacts("p", "button", "Row", listItem = true)))
        assertFalse(l.sens(RowFacts("p", "button", "Send")))
    }

    @Test fun aNameLongerThan24CharactersIsSens() {
        assertFalse(l.sens(RowFacts("p", "button", "x".repeat(24))))
        assertTrue(l.sens(RowFacts("p", "button", "x".repeat(25))))
        // 25 code points that are 50 chars wide
        assertTrue(l.sens(RowFacts("p", "button", "\uD83D\uDE00".repeat(25))))
        assertFalse(l.sens(RowFacts("p", "button", "\uD83D\uDE00".repeat(24))))
    }

    @Test fun labelBundlesTheFour() {
        val out = l.label(RowFacts("com.example.chat", "textfield", "Message", idName = "entry", value = "hello", editable = true, imeAction = 4, inputType = 0x81))
        assertTrue(out.secure && out.sens)
        assertEquals("send", out.enterRisk)
        assertNull(out.risk)
    }

    @Test fun profilesLoadAndNameOnlyKnownMessengers() {
        val p = AppProfiles.load()
        assertEquals("send", p.riskOf("com.whatsapp", "send"))
        assertNull(p.riskOf("com.whatsapp", "nothing"))
        assertTrue(p.packages.size >= 4)
        assertTrue(AppProfiles.empty.packages.isEmpty())
    }
}
