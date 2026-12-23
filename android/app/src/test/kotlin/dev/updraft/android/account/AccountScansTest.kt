package dev.updraft.android.account

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The scans of docs/ACCOUNTS-SPEC.md AC1, AC4, 10.1 and 10.4 over the app's sources. Each scanner is tested on deliberate violations first, so that it
 * cannot pass by finding nothing.
 */
class AccountScansTest {
    private val repo = File(System.getProperty("updraft.repoRoot")!!)
    private val src = File("src")
    private val all: List<File> = src.walkTopDown().filter { it.isFile && it.extension == "kt" && !it.invariantSeparatorsPath.substringAfter("src/").startsWith("test") }.toList()
    private fun rel(f: File) = f.invariantSeparatorsPath.substringAfter("src/")
    private fun code(text: String): String = Regex("/\\*[\\s\\S]*?\\*/").replace(text, "").lines().joinToString("\n") { it.substringBefore("//") }

    private val accountTokens = listOf("dev.updraft.core.account", "dev.updraft.android.account", "AccountController", "AccountSession", "AuthLatch", "AccountVault", "AccountIdentity", "AccountBuild", "AcctScreen", "wallActive", "walled", "AccountWall")

    private fun usesAccount(text: String): List<String> = code(text).let { c -> accountTokens.filter { c.contains(it) } }

    @Test fun theScannerFindsEachAccountToken() {
        for (t in accountTokens) assertTrue(t, usesAccount("import $t.Foo\nval x = $t").isNotEmpty())
        assertEquals(emptyList<String>(), usesAccount("// AccountController is mentioned here only\nval x = container.actionHold"))
    }

    /** AC1: the service, the overlay, voice, realtime, capture, offline and the two other services never import account code. */
    @Test fun noRunPathModuleOfTheAppImportsTheAccountCode() {
        val guarded = all.filter { f ->
            val r = rel(f)
            listOf("main/kotlin/dev/updraft/android/service/", "full/kotlin/dev/updraft/android/service/", "play/kotlin/dev/updraft/android/service/", "main/kotlin/dev/updraft/android/overlay/", "main/kotlin/dev/updraft/android/voice/",
                "main/kotlin/dev/updraft/android/realtime/", "main/kotlin/dev/updraft/android/capture/", "main/kotlin/dev/updraft/android/offline/").any { r.startsWith(it) } ||
                r in setOf("main/kotlin/dev/updraft/android/UpdraftAccessibilityService.kt", "main/kotlin/dev/updraft/android/UpdraftTileService.kt", "main/kotlin/dev/updraft/android/VoiceService.kt", "main/kotlin/dev/updraft/android/RecordingService.kt", "main/kotlin/dev/updraft/android/UpdraftApplication.kt")
        }
        assertTrue(guarded.size > 30)
        assertEquals(emptyList<String>(), guarded.flatMap { f -> usesAccount(f.readText()).map { "${rel(f)}: $it" } })
    }

    @Test fun onlyTheContainerTheShellTheScreensAndTheDataFilesKnowTheAccountCode() {
        val allowed = { r: String ->
            r.startsWith("main/kotlin/dev/updraft/android/account/") || r.startsWith("noGoogleSignIn/") || r.startsWith("googleSignIn/") ||
                r in setOf(
                    "main/kotlin/dev/updraft/android/AppContainer.kt", "main/kotlin/dev/updraft/android/model/AccountController.kt", "main/kotlin/dev/updraft/android/model/AppController.kt",
                    "main/kotlin/dev/updraft/android/data/AccountVault.kt", "main/kotlin/dev/updraft/android/data/AccountIdentity.kt", "main/kotlin/dev/updraft/android/ui/AccountScreens.kt",
                    "main/kotlin/dev/updraft/android/ui/Home.kt", "main/kotlin/dev/updraft/android/ui/SettingsScreen.kt", "main/kotlin/dev/updraft/android/ui/Onboarding.kt", "main/kotlin/dev/updraft/android/ui/UpdraftApp.kt",
                    "main/kotlin/dev/updraft/android/ui/ProviderScreen.kt", "main/kotlin/dev/updraft/android/ui/WorkflowsScreen.kt",
                )
        }
        val outside = all.filter { usesAccount(it.readText()).isNotEmpty() && !allowed(rel(it)) }.map { rel(it) }
        assertEquals(emptyList<String>(), outside)
    }

    @Test fun theRestClientIsBuiltOnlyInTheContainerAndOnlyAfterTheConfigurationGuard() {
        val builders = all.filter { Regex("""\bAuthApi\(""").containsMatchIn(code(it.readText())) }.map { rel(it) }
        assertEquals(listOf("main/kotlin/dev/updraft/android/AppContainer.kt"), builders)
        val container = code(File("src/main/kotlin/dev/updraft/android/AppContainer.kt").readText())
        val guard = container.indexOf("val cfg = accountConfig ?: return@lazy null")
        assertTrue(guard > 0 && container.indexOf("AuthApi(") > guard)
        assertTrue("the latch is only created behind the configuration", container.indexOf("AuthLatch(") < 0 || container.indexOf("val authLatch: AuthLatch by lazy") > 0)
        assertTrue(container.contains("val actionHold: ActionHold get() = holdOverride ?: if (accountConfig != null) authLatch else ActionHold.NONE"))
    }

    /** 7.1: the wall is a screen. It makes no `StartPermit`, no utterance, no run: nothing of the account UI or model can start listening or a task. */
    @Test fun noAccountSourceCanStartARunOrListening() {
        val files = all.filter { val r = rel(it); r.startsWith("main/kotlin/dev/updraft/android/account/") || r == "main/kotlin/dev/updraft/android/model/AccountController.kt" || r == "main/kotlin/dev/updraft/android/ui/AccountScreens.kt" }
        assertTrue(files.size >= 4)
        val banned = listOf("StartPermit", "Utterance", "HostLink", "startRun", "startWorkflow", "submitAsk", "toggleMic", "toggleAskMic", "talkLive", "Env(", "askText", "VoicePort", "RealtimePort")
        for (f in files) { val c = code(f.readText()); for (b in banned) assertTrue("${rel(f)}: $b", !c.contains(b)) }
    }

    /** AC12, R12: the service host's screen prefetch is held while the account hold is (it reads the host's one reason). */
    @Test fun theScreenPrefetchOfTheServiceHostReadsTheHoldReasonWhichIncludesTheLatch() {
        val host = code(File("src/main/kotlin/dev/updraft/android/service/ServiceHost.kt").readText())
        assertTrue(host.contains("holdReason() != null"))
        assertTrue(host.contains("container.actionHold.held()) return \"latch\""))
    }

    @Test fun noAccountSourceReadsAnIntentLogsOrOpensABrowser() {
        val files = all.filter { val r = rel(it); r.startsWith("main/kotlin/dev/updraft/android/account/") || r in setOf("main/kotlin/dev/updraft/android/model/AccountController.kt", "main/kotlin/dev/updraft/android/ui/AccountScreens.kt", "main/kotlin/dev/updraft/android/data/AccountVault.kt", "main/kotlin/dev/updraft/android/data/AccountIdentity.kt") || r.startsWith("noGoogleSignIn/") || r.startsWith("googleSignIn/") }
        assertTrue(files.size >= 5)
        val banned = listOf(Regex("""(?<![A-Za-z_])(intent|getIntent|onNewIntent|extras|startActivity|Intent\()"""), Regex("""\b(Log\.|println\(|printStackTrace|Timber)"""), Regex("""\b(WebView|openUri|LocalUriHandler|CustomTabs|ACTION_VIEW)\b"""))
        for (f in files) for (b in banned) assertTrue("${rel(f)}: ${b.pattern}", !b.containsMatchIn(code(f.readText())))
    }

    /** 10.4: the three artifacts are imported by one file, and in no other source set. */
    @Test fun theCredentialManagerLibrariesAreImportedByExactlyOneFile() {
        val re = Regex("""import\s+(androidx\.credentials|com\.google\.android\.gms|com\.google\.android\.libraries\.identity)""")
        val importers = all.filter { re.containsMatchIn(code(it.readText())) }.map { rel(it) }
        assertTrue(importers.toString(), importers.isEmpty() || importers == listOf("googleSignIn/kotlin/dev/updraft/android/account/CredentialManagerGoogle.kt"))
        // the core never sees them
        val core = File("../core/src").walkTopDown().filter { it.isFile && it.extension == "kt" }.filter { re.containsMatchIn(code(it.readText())) }.toList()
        assertEquals(emptyList<File>(), core)
        // the no-op twin exists with the same class name and constructor
        val noop = File("src/noGoogleSignIn/kotlin/dev/updraft/android/account/CredentialManagerGoogle.kt").readText()
        val real = File("src/googleSignIn/kotlin/dev/updraft/android/account/CredentialManagerGoogle.kt")
        if (real.isFile) {
            val sig = Regex("""class CredentialManagerGoogle\(([^)]*)\)""")
            val shape = { t: String -> sig.find(t)!!.groupValues[1].replace("private val ", "").replace(Regex("\\s+"), " ") }
            assertEquals(shape(noop), shape(real.readText()))
        }
    }

    // ----- section 5 rule 3: no account verb in anything a voice or a model can reach -----

    private val verbs = listOf("sign in", "sign out", "sign up", "log in", "log out", "logout", "login", "sign-in", "delete account", "delete my account", "password", "account")

    @Test fun noInstantGrammarNoDeviceGrammarAndNoPromptHasAnAccountVerb() {
        val data = File(repo, "shared/data")
        val files = listOf("instant-grammar", "stream-grammar", "device-grammar").flatMap { File(data, it).listFiles()!!.toList() } + File(data, "prompts.json")
        assertTrue(files.size > 20)
        val bad = files.flatMap { f -> val t = f.readText().lowercase(java.util.Locale.ROOT); verbs.filter { t.contains(it) }.map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun noToolOfTheLiveConversationNamesAnAccountAction() {
        val dir = File("../core/src/main/kotlin/dev/updraft/core/realtime")
        val files = dir.listFiles()!!.filter { it.extension == "kt" }
        assertTrue(files.isNotEmpty())
        val bad = files.flatMap { f -> val t = code(f.readText()).lowercase(java.util.Locale.ROOT); listOf("sign in", "sign out", "signin", "signout", "login", "logout", "account").filter { t.contains(it) }.map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun noRouteOfNavIsReachableFromACommandOnlyScreensNavigateToTheAccountScreens() {
        // Dest.Account is navigated to from a button of Settings and of the wall, and by nothing else
        val users = all.filter { Regex("""Dest\.Account\b""").containsMatchIn(code(it.readText())) }.map { rel(it) }.toSet()
        assertEquals(setOf("main/kotlin/dev/updraft/android/ui/SettingsScreen.kt", "main/kotlin/dev/updraft/android/ui/AccountScreens.kt", "main/kotlin/dev/updraft/android/ui/UpdraftApp.kt", "main/kotlin/dev/updraft/android/ui/WorkflowsScreen.kt", "main/kotlin/dev/updraft/android/ui/ProviderScreen.kt"), users)
        // the manifest declares no account component, scheme or action of its own: only removals of what a library would add (comments and removals do not count)
        val manifest = Regex("<!--[\\s\\S]*?-->").replace(File("src/main/AndroidManifest.xml").readText(), "").lines().filterNot { it.contains("tools:node=\"remove\"") }.joinToString("\n")
        assertTrue("no account name, scheme or action in the manifest", !manifest.contains("account", ignoreCase = true) && !manifest.contains("credentials", ignoreCase = true))
    }
}
