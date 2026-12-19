package dev.updraft.core.audit

import dev.updraft.core.commands.Command
import dev.updraft.core.commands.CommandArgs
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.Verb
import dev.updraft.core.gate.GateFixtures.cmd
import dev.updraft.core.gate.GateFixtures.el
import dev.updraft.core.gate.GateFixtures.flag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditTest {
    private val save = el(1, "Save", "button")
    private val field = el(2, "Search", "textfield")

    @Test fun typedTextIsNeverStoredOnlyItsLength() {
        val line = auditDescribe(cmd("type #2 \"my secret password\"", field))
        assertEquals("Type 18 characters into textfield \"Search\"", line)
        assertFalse(line.contains("secret"))
    }

    @Test fun aPrivateTargetIsWrittenAsContent() {
        val inbox = el(1, "Ava: meet at 9", "row", null, flag("sens"))
        assertEquals("Tap row \"[content]\"", auditDescribe(cmd("tap #1", inbox)))
        assertEquals("Type 2 characters into row \"[content]\"", auditDescribe(cmd("type #1 \"hi\"", inbox)))
    }

    @Test fun aLiveSensitiveTargetOfACoordinateTapIsHiddenToo() {
        val inbox = el(1, "Ava: meet at 9", "row", null, flag("sens"))
        assertEquals("Tap row \"[content]\"", auditDescribe(cmd("tap 10 10"), inbox))
    }

    @Test fun sayNoteAnswerAndDoneDropTheirText() {
        assertEquals("Say", auditDescribe(cmd("say \"private\"")))
        assertEquals("Note", auditDescribe(cmd("note \"private\"")))
        assertEquals("Answer", auditDescribe(cmd("answer \"private\"")))
        assertEquals("Done", auditDescribe(cmd("done \"private\"")))
    }

    @Test fun namesAreCutAtFortyCharacters() {
        val long = el(1, "n".repeat(80), "button")
        assertEquals("Tap button \"${"n".repeat(40)}\"", auditDescribe(cmd("tap #1", long)))
        assertEquals("Open ${"x".repeat(40)}", auditDescribe(cmd("open \"${"x".repeat(60)}\"")))
    }

    @Test fun theOtherVerbsHaveShortLines() {
        assertEquals("Tap at 5, 6", auditDescribe(cmd("tap 5 6")))
        assertEquals("Press enter", auditDescribe(cmd("press enter")))
        assertEquals("Scroll", auditDescribe(cmd("scroll down")))
        assertEquals("Swipe", auditDescribe(cmd("drag 1 1 2 2")))
        assertEquals("Focus textfield \"Search\"", auditDescribe(cmd("focus #2", field)))
        assertEquals("Wait", auditDescribe(cmd("wait 100")))
        assertEquals("Clear", auditDescribe(cmd("clear")))
    }

    @Test fun noCommandIsAnEmptyLineAndAnUnknownVerbIsCapitalised() {
        assertEquals("", auditDescribe(null as dev.updraft.core.commands.ParsedLine?))
        assertEquals("", auditDescribe(null as String?, null))
        assertEquals("Zzz", auditDescribe("zzz", CommandArgs()))
        assertEquals("Press undefined", auditDescribe(Command(Verb.PRESS, CommandArgs(), "")))
    }

    @Test fun anElementWithoutARoleIsWrittenAsUndefinedLikeThePwa() {
        val e = Element(kotlinx.serialization.json.buildJsonObject { })
        assertEquals("Tap undefined \"\"", auditDescribe("tap", CommandArgs(), e))
    }

    // ---------- the log ----------

    private fun entry(t: Long, app: String = "notes") = AuditEntry(t = t, app = app, verb = "tap", desc = "Tap")

    @Test fun theLogKeepsTheNewestThreeHundredAndListsNewestFirst() {
        val log = AuditLog(MemoryAuditStore())
        for (i in 1..350) log.record(entry(i.toLong()))
        val all = log.list(limit = 1000)
        assertEquals(300, all.size)
        assertEquals(350L, all.first().t)
        assertEquals(51L, all.last().t)
    }

    @Test fun listFiltersByAppAndHonoursTheLimit() {
        val log = AuditLog(MemoryAuditStore())
        for (i in 1..10) log.record(entry(i.toLong(), if (i % 2 == 0) "notes" else "shop"))
        assertEquals(listOf(10L, 8L, 6L), log.list(app = "notes", limit = 3).map { it.t })
        assertEquals(50, AuditLog(MemoryAuditStore()).also { l -> repeat(80) { l.record(entry(it.toLong())) } }.list().size)
    }

    @Test fun clearEmptiesTheLog() {
        val log = AuditLog(MemoryAuditStore())
        log.record(entry(1))
        log.clear()
        assertTrue(log.list().isEmpty())
    }

    @Test fun aFailingStoreNeverThrowsIntoTheRun() {
        val broken = object : AuditStore {
            override fun read(): List<AuditEntry> = throw IllegalStateException("disk")
            override fun write(entries: List<AuditEntry>) = throw IllegalStateException("disk")
            override fun clear() = throw IllegalStateException("disk")
        }
        val log = AuditLog(broken)
        assertNull(log.record(entry(1)))
        assertTrue(log.list().isEmpty())
        log.clear()
    }

    @Test fun anEntryHasTheDefaultsOfThePwa() {
        val e = AuditEntry(t = 5)
        assertEquals("cmd", e.kind)
        assertEquals("phone", e.surface)
        assertEquals("ran", e.outcome)
        assertFalse(e.confirmed)
        assertNotNull(AuditLog(MemoryAuditStore()).record(e))
    }
}
