package dev.updraft.core.golden

import java.util.Locale
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Golden parity for the modules this phase ports (docs/NATIVE-APPS-SPEC.md 2.5): 100% of cases, no divergence accepted. */
class GoldenReplayTest {
    private fun assertAllPass(module: String) {
        val out = Replay.module(module)
        assertTrue("$module: ${out.failures.size} of ${out.total} cases differ:\n" + out.failures.take(15).joinToString("\n"), out.failures.isEmpty())
        assertEquals(Golden.diverged(module).size, out.skipped)
    }

    @Test fun textnormGoldenPasses() = assertAllPass("textnorm")

    @Test fun commandsGoldenPasses() = assertAllPass("commands")

    @Test fun textnormGoldenPassesUnderTurkishLocale() = underTurkish { assertAllPass("textnorm") }

    @Test fun commandsGoldenPassesUnderTurkishLocale() = underTurkish { assertAllPass("commands") }

    @Test fun safetyGoldenPasses() = assertAllPass("safety")

    @Test fun permissionsGoldenPasses() = assertAllPass("permissions")

    @Test fun appsGoldenPasses() = assertAllPass("apps")

    @Test fun auditGoldenPasses() = assertAllPass("audit")

    @Test fun i18nGoldenPasses() = assertAllPass("i18n")

    @Test fun policyModulesGoldenPassUnderTurkishLocale() = underTurkish {
        for (m in listOf("safety", "permissions", "apps", "audit", "i18n")) assertAllPass(m)
    }

    @Test fun instantGoldenPasses() = assertAllPass("instant")

    @Test fun promptGoldenPasses() = assertAllPass("prompt")

    @Test fun voiceGoldenPasses() = assertAllPass("voice")

    @Test fun providersGoldenPassesForTheFunctionsThatExistNatively() {
        val out = Replay.module("providers", only = AgentGolden.partial.getValue("providers"))
        assertTrue("providers: ${out.failures.size} of ${out.total} cases differ:\n" + out.failures.take(15).joinToString("\n"), out.failures.isEmpty())
        assertTrue(out.total >= 80)
    }

    @Test fun agentModulesGoldenPassUnderTurkishLocale() = underTurkish {
        for (m in listOf("instant", "prompt", "voice")) assertAllPass(m)
    }

    @Test fun partialClaimsNameOnlyFunctionsThatHaveAHandler() {
        for ((m, fns) in AgentGolden.partial) for (f in fns) assertTrue("$m.$f", GoldenRegistry.has(m, f))
    }

    @Test fun divergencesFileHasNoRows() {
        val strict = setOf("commands", "textnorm", "safety", "permissions", "instant")
        assertEquals("DIVERGENCES.md must stay empty for $strict", emptyList<List<String>>(), Golden.divergenceRows().filter { it.size > 1 && it[1] in strict })
        for (r in Golden.divergenceRows()) assertTrue("a divergence needs a reason: $r", r.size >= 4 && r[3].length > 10)
    }

    @Test fun everyManifestFunctionOfAClaimedModuleHasAHandler() {
        val modules = Golden.manifest()["modules"]!!.jsonObject
        for (m in GoldenRegistry.claimed) {
            val fns = modules[m]!!.jsonObject["functions"]!!.jsonObject.keys
            for (f in fns) assertTrue("manifest lists $m.$f but the replay has no entry for it", GoldenRegistry.has(m, f))
        }
    }

    @Test fun corpusIsAtLeastTheSpecMinimum() {
        val mins = Golden.manifest()["minimums"]!!.jsonObject
        for (m in listOf("commands", "textnorm", "safety", "permissions", "instant", "prompt")) {
            val n = Golden.cases(m).size
            val min = mins[m]!!.jsonPrimitive.int
            assertTrue("$m has $n cases, the minimum is $min", n >= min)
        }
    }

    @Test fun replayCountsEveryCaseOfTheFiles() {
        val modules = Golden.manifest()["modules"]!!.jsonObject
        for (m in GoldenRegistry.claimed) {
            assertEquals(modules[m]!!.jsonObject["cases"]!!.jsonPrimitive.int, Replay.module(m).total)
        }
    }

    private fun underTurkish(block: () -> Unit) {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("tr", Locale.getDefault().language)
            block()
        } finally {
            Locale.setDefault(saved)
        }
    }
}
