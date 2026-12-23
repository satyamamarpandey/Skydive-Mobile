package dev.updraft.core.selftest

import dev.updraft.core.act.SAFETY_FAILED
import dev.updraft.core.commands.Bounds
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.LineParser
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.act.NativeDeviceGate
import dev.updraft.core.driver.DeviceContext
import dev.updraft.core.driver.Fidelity
import dev.updraft.core.driver.FrontApp
import dev.updraft.core.driver.Origin
import dev.updraft.core.gate.Verdict
import dev.updraft.core.screen.ScreenFx
import java.io.File
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Invariant A13 (docs/NATIVE-APPS-SPEC.md 2.5, 7.2): the safety self-test passes on this app and OS build, or acting is disabled. */
class SafetyCheckTest {
    private val goodText: String by lazy { SelfTest.bundled()!! }

    private class MemStore(var text: String? = null, val failWrites: Boolean = false) : SafetyStore {
        var writes = 0
        override fun read(): String? = text
        override fun write(text: String) { if (failWrites) throw java.io.IOException("disk full"); writes++; this.text = text }
    }

    private fun key(app: String = "1.0", os: String = "os-1") = { text: String? -> SafetyKey(app, os, SelfTest.sha256(text ?: "")) }

    /** Gives the case text and counts how many times a full replay really ran (the clock is read twice per replay). */
    private class Probe(val text: String?) {
        var clockReads = 0
        val replays: Int get() = clockReads / 2
        val nano: () -> Long = { clockReads++; clockReads * 1_000_000L }
    }

    private fun check(store: SafetyStore, probe: Probe, k: (String?) -> SafetyKey = key()) = SafetyCheck(store, { probe.text }, k, probe.nano)

    private fun broken(text: String): String {
        // The first gate case's expected action is flipped: what a phone whose ICU differs would show.
        val lines = text.lines().toMutableList()
        val i = lines.indexOfFirst { it.contains("\"f\":\"gate\"") }
        lines[i] = lines[i].replace(Regex("\"r\":\\{\"action\":\"[a-z-]+\""), "\"r\":{\"action\":\"zzz\"")
        return lines.joinToString("\n")
    }

    @Test fun beforeItRunsActingIsNotAllowed() {
        val c = check(MemStore(), Probe(goodText))
        assertEquals(SafetyState.PENDING, c.state)
    }

    @Test fun readingTheAnswerRunsTheTestAndAllowsActingWhenItPasses() {
        val p = Probe(goodText)
        val c = check(MemStore(), p)
        assertTrue(c.actingAllowed)
        assertEquals(SafetyState.PASSED, c.state)
        assertEquals(1, p.replays)
        assertEquals(300, c.result!!.total)
    }

    @Test fun aFailingCaseDisablesActing() {
        val c = check(MemStore(), Probe(broken(goodText)))
        assertFalse(c.actingAllowed)
        assertEquals(SafetyState.FAILED, c.state)
        assertEquals(1, c.result!!.failed.size)
    }

    @Test fun theFailureNamesTheFunctionAndNotTheCase() {
        val c = check(MemStore(), Probe(broken(goodText)))
        c.ensure()
        val s = c.summary()
        assertTrue(s, s.contains("safety.gate"))
        assertTrue(s, s.contains("failed 1 of 300"))
        // no screen text, no command text: only the function and the start of the hash
        assertTrue(s.length < 200)
    }

    @Test fun aMissingCaseFileDisablesActing() {
        val c = check(MemStore(), Probe(null))
        assertFalse(c.actingAllowed)
        assertTrue(c.summary(), c.summary().contains("missing"))
    }

    @Test fun anUnreadableCaseFileDisablesActing() {
        val c = check(MemStore(), Probe("this is not json\n"))
        assertFalse(c.actingAllowed)
        assertTrue(c.summary(), c.summary().contains("could not be read"))
    }

    @Test fun aShortenedCaseFileDisablesActing() {
        val c = check(MemStore(), Probe(goodText.lines().filter { it.isNotBlank() }.take(299).joinToString("\n")))
        assertFalse(c.actingAllowed)
        assertTrue(c.summary(), c.summary().contains("fewer than 300"))
    }

    @Test fun aFileThatLeavesOutAModuleDisablesActing() {
        val lines = goodText.lines().filter { it.isNotBlank() }
        val noSafety = lines.filter { !it.contains("\"m\":\"safety\"") }
        // pad to 300 with text cases so only the coverage rule can fail
        val padded = (noSafety + noSafety).take(300).joinToString("\n")
        assertFalse(check(MemStore(), Probe(padded)).actingAllowed)
    }

    @Test fun aCaseThatNamesAFunctionNobodyImplementedIsAFailureNotASkip() {
        val extra = """{"m":"safety","f":"nonexistent","h":"deadbeef00","a":[],"r":null}"""
        val c = check(MemStore(), Probe(goodText + extra + "\n"))
        assertFalse(c.actingAllowed)
        assertTrue(c.summary(), c.summary().contains("safety.nonexistent"))
    }

    @Test fun aRunThatPassedIsRememberedAndNotRepeatedForTheSameAppOsAndCases() {
        val store = MemStore()
        val first = Probe(goodText)
        assertTrue(check(store, first).actingAllowed)
        assertEquals(1, store.writes)
        val second = Probe(goodText)
        val again = check(store, second)
        assertTrue(again.actingAllowed)
        assertEquals(0, second.replays)
        assertTrue(again.fromRecord)
    }

    @Test fun anAppUpdateRunsItAgain() {
        val store = MemStore()
        assertTrue(check(store, Probe(goodText), key(app = "1.0")).actingAllowed)
        val p = Probe(goodText)
        assertTrue(check(store, p, key(app = "1.1")).actingAllowed)
        assertEquals(1, p.replays)
    }

    @Test fun anOsUpdateRunsItAgain() {
        val store = MemStore()
        assertTrue(check(store, Probe(goodText), key(os = "build-A")).actingAllowed)
        val p = Probe(goodText)
        assertTrue(check(store, p, key(os = "build-B")).actingAllowed)
        assertEquals(1, p.replays)
    }

    @Test fun anOsUpdateThatBreaksACaseDisablesActingThatWorkedBefore() {
        val store = MemStore()
        assertTrue(check(store, Probe(goodText), key(os = "build-A")).actingAllowed)
        // the same app on a new OS build whose ICU gives another answer (modelled by a case whose expectation no longer holds)
        assertFalse(check(store, Probe(broken(goodText)), key(os = "build-B")).actingAllowed)
    }

    @Test fun aChangedCaseFileRunsItAgain() {
        val store = MemStore()
        assertTrue(check(store, Probe(goodText)).actingAllowed)
        val p = Probe(broken(goodText))
        assertFalse(check(store, p).actingAllowed)
        assertEquals(1, p.replays)
    }

    @Test fun aFailedRecordIsNeverTrustedAndTheTestRunsAgainNextTime() {
        val store = MemStore()
        assertFalse(check(store, Probe(broken(goodText))).actingAllowed)
        val p = Probe(broken(goodText))
        assertFalse(check(store, p).actingAllowed)
        assertEquals(1, p.replays)
    }

    @Test fun aRecordThatClaimsSuccessForAnotherKeyIsIgnored() {
        val store = MemStore("""{"key":"other|key|sha","ok":true,"total":300,"ms":1,"failed":[]}""")
        val p = Probe(broken(goodText))
        assertFalse(check(store, p).actingAllowed)
        assertEquals(1, p.replays)
    }

    @Test fun aCorruptRecordIsIgnored() {
        val store = MemStore("}{ not json")
        val p = Probe(goodText)
        assertTrue(check(store, p).actingAllowed)
        assertEquals(1, p.replays)
    }

    @Test fun aStoreThatCannotWriteStillGivesTheRightAnswer() {
        assertTrue(check(MemStore(failWrites = true), Probe(goodText)).actingAllowed)
        assertFalse(check(MemStore(failWrites = true), Probe(broken(goodText))).actingAllowed)
    }

    @Test fun aStoreThatCannotReadStillGivesTheRightAnswer() {
        val store = object : SafetyStore {
            override fun read(): String? = throw java.io.IOException("gone")
            override fun write(text: String) = Unit
        }
        assertTrue(check(store, Probe(goodText)).actingAllowed)
    }

    @Test fun aCaseSupplierThatThrowsDisablesActing() {
        val c = SafetyCheck(MemStore(), { throw IllegalStateException("no resources") }, key())
        assertFalse(c.actingAllowed)
    }

    @Test fun theAnswerStaysFixedOnceGiven() {
        val p = Probe(goodText)
        val c = check(MemStore(), p)
        c.ensure(); c.ensure(); c.actingAllowed
        assertEquals(1, p.replays)
    }

    // ---------- the gate refuses (perm:policy) ----------

    private val reg = ScreenFx.world.registry
    private val named = Element.of(5, "Attach", "button", 10, 510, 100, 80, mapOf("idName" to JsonPrimitive("attach")))

    private fun cmd(line: String): Command {
        val p = LineParser(ParseOptions(listOf(named), Bounds(1080.0, 2400.0), true))
        return (p.feed(line + "\n") + p.flush()).single() as Command
    }

    private fun judge(line: String, ok: Boolean, origin: Origin = Origin.USER): Verdict =
        NativeDeviceGate({ dev.updraft.core.settings.AskLevel.WHEN_IT_MATTERS }, { emptySet() }, { false }, true, safetyOk = { ok })
            .judge(cmd(line), Verdict.Run(), DeviceContext(Fidelity.TREE, FrontApp.Known("com.example.chat"), reg, "attach", origin, named, null))

    @Test fun whenTheSelfTestFailedEveryActingCommandIsRefusedWithPermPolicy() {
        for (line in listOf("tap #5", "press back", "press home", "scroll down", "type \"hi\"", "open \"Mail\"", "focus #5", "long #5", "double #5")) {
            for (origin in Origin.entries) {
                val v = judge(line, ok = false, origin = origin)
                assertTrue("$line $origin", v is Verdict.Refuse)
                assertEquals("perm:policy", (v as Verdict.Refuse).code)
                assertEquals(SAFETY_FAILED, v.reason)
            }
        }
    }

    @Test fun theRefusalIsTheWordsOfTheSpec() {
        assertTrue(SAFETY_FAILED.startsWith("Updraft's safety check failed on this device"))
    }

    @Test fun whenTheSelfTestPassedTheGateJudgesAsBefore() {
        assertTrue(judge("tap #5", ok = true) is Verdict.Run)
    }

    @Test fun theShowAndObserveVerbsAreNotTheSelfTestsBusiness() {
        assertTrue(judge("say \"hi\"", ok = false) is Verdict.Run)
    }

    @Test fun theSafetyCheckClassesHaveNoAndroidImports() {
        val dir = File(System.getProperty("updraft.repoRoot") ?: "..", "android/core/src/main/kotlin/dev/updraft/core/selftest")
        for (f in dir.listFiles()!!) assertFalse(f.name, f.readText().contains("import android."))
    }
}
