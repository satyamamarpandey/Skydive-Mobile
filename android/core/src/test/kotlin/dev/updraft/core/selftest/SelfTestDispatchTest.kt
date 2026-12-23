package dev.updraft.core.selftest

import dev.updraft.core.golden.Golden
import dev.updraft.core.golden.GoldenRegistry
import java.util.Locale
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's dispatch is not a second implementation: over the whole corpus it answers exactly as the build's golden replay does. */
class SelfTestDispatchTest {
    private fun fullCorpusPasses(module: String) {
        val bad = ArrayList<String>()
        var n = 0
        for (c in Golden.cases(module)) {
            if (c.isSession || c.threw != null || c.module != module || !SelfTestDispatch.has(c.module, c.function)) continue
            n++
            val got = try { SelfTestDispatch.call(c.module, c.function, c.args) } catch (t: Throwable) { bad.add("${c.hash} threw ${t::class.simpleName}"); continue }
            if (!SelfTestDispatch.same(got, c.result ?: JsonNull)) bad.add(c.hash)
        }
        assertTrue("$module: ${bad.size} of $n differ: ${bad.take(5)}", bad.isEmpty())
        assertTrue("$module replayed only $n cases", n > 1000)
    }

    @Test fun textnormFullCorpus() = fullCorpusPasses("textnorm")

    @Test fun commandsFullCorpus() = fullCorpusPasses("commands")

    @Test fun safetyFullCorpus() = fullCorpusPasses("safety")

    @Test fun theDispatchAgreesWithTheTestRegistryOnEveryFunctionItClaims() {
        for (f in SelfTestDispatch.functions) {
            val (m, fn) = f.split('.')
            assertTrue(f, GoldenRegistry.has(m, fn))
        }
    }

    @Test fun theSelfTestPassesUnderATurkishDefaultLocale() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val r = SelfTest.runText(SelfTest.bundled())
            assertTrue(r.summary(), r.ok)
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test fun theReplayOfThreeHundredCasesIsFastOnTheJvm() {
        SelfTest.runText(SelfTest.bundled()) // warm up
        val r = SelfTest.runText(SelfTest.bundled())
        assertEquals(300, r.total)
        // The spec asks for under 100 ms on a phone (device item); the JVM is far faster, so a generous bound only catches an accidental quadratic loop.
        assertTrue("took ${r.millis} ms", r.millis < 2000)
    }

    @Test fun anUnknownFunctionThrowsInTheDispatch() {
        var threw = false
        try { SelfTestDispatch.call("safety", "nope", kotlinx.serialization.json.JsonArray(emptyList())) } catch (_: IllegalStateException) { threw = true }
        assertTrue(threw)
    }
}
