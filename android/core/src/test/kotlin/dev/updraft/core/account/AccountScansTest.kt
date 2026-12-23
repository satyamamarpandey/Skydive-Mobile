package dev.updraft.core.account

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** AC1 and the confinement rules of ACCOUNTS-SPEC 10.1 as scans of the sources. */
class AccountScansTest {
    private val root = File("src/main/kotlin/dev/updraft/core")
    private val all = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    private val accountFiles = all.filter { it.invariantSeparatorsPath.contains("/core/account/") }

    private fun code(f: File): String = Regex("/\\*[\\s\\S]*?\\*/").replace(f.readText(), "").lines().joinToString("\n") { it.substringBefore("//") }

    @Test fun thereAreAccountFilesToScan() {
        assertTrue(accountFiles.size >= 10)
        assertTrue(all.size > 100)
    }

    @Test fun noOtherPackageOfTheCoreImportsTheAccountCode() {
        // AC1: gate, policy, act, confirm, kill, workflow, agent, commands, instant, driver (and everything else) never see an account
        val bad = all.filter { it !in accountFiles && Regex("""dev\.updraft\.core\.account\b""").containsMatchIn(code(it)) }.map { it.path }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun theAccountCodeImportsNothingOfTheGatesAndNoAndroidOrPlayServicesType() {
        val bad = accountFiles.flatMap { f ->
            val c = code(f)
            listOf("dev.updraft.core.gate", "dev.updraft.core.policy", "dev.updraft.core.agent", "dev.updraft.core.driver", "dev.updraft.core.settings", "dev.updraft.core.commands", "dev.updraft.core.workflow", "dev.updraft.core.audit", "android.", "androidx.", "com.google.")
                .filter { Regex("""import\s+${Regex.escape(it)}""").containsMatchIn(c) }.map { "${f.name}: $it" }
        }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun theOnlyThingOfActTheAccountCodeKnowsIsTheHoldInterface() {
        val imports = accountFiles.flatMap { f -> Regex("""import\s+dev\.updraft\.core\.act\.(\w+)""").findAll(code(f)).map { it.groupValues[1] }.toList() }.toSet()
        assertEquals(setOf("ActionHold"), imports)
    }

    @Test fun onlyTheRestClientImportsOkHttpAndNoAccountFileLogs() {
        val http = accountFiles.filter { Regex("""import\s+okhttp3""").containsMatchIn(code(it)) }.map { it.name }
        assertEquals(listOf("AuthApi.kt"), http)
        val banned = Regex("""\b(println|print|printStackTrace|Log\.[a-z]|Timber|System\.(out|err))\b""")
        assertEquals(emptyList<String>(), accountFiles.filter { banned.containsMatchIn(code(it)) }.map { it.name })
    }

    @Test fun theHostsAreCompileTimeConstantsAndNoUrlIsBuiltFromAnythingElse() {
        val api = code(File(root, "account/AuthApi.kt"))
        assertTrue(api.contains("AuthEndpoints.TOOLKIT_HOST") && api.contains("AuthEndpoints.TOKEN_HOST"))
        assertEquals("every URL is built from the two constants", 0, Regex("""\.host\(\s*(?!host\b)""").findAll(api).count())
        val config = code(File(root, "account/AccountConfig.kt"))
        assertTrue(config.contains("const val TOOLKIT_HOST: String = \"identitytoolkit.googleapis.com\""))
        assertTrue(config.contains("const val TOKEN_HOST: String = \"securetoken.googleapis.com\""))
        // no other host appears in any account source (the client ids are not hosts)
        val hosts = accountFiles.flatMap { Regex("""[a-z0-9-]+\.googleapis\.com|accounts\.google\.com""").findAll(code(it)).map { m -> m.value }.toList() }.toSet()
        assertEquals(setOf("identitytoolkit.googleapis.com", "securetoken.googleapis.com"), hosts)
    }

    @Test fun theLatchIsTheOnlyHolderOfActionHoldInTheAccountPackage() {
        val impl = accountFiles.filter { Regex(""":\s*ActionHold\b""").containsMatchIn(code(it)) }.map { it.name }
        assertEquals(listOf("AuthLatch.kt"), impl)
    }
}
