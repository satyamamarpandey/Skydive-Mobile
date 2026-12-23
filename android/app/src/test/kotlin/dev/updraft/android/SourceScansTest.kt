package dev.updraft.android

import dev.updraft.core.i18n.NativeStrings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scans of `app/src/main` for the A6 rules: every control goes through Controls.kt (TalkBack), nothing from a model or another app is
 * drawn except as plain `Text`, no window of the app reads the intent that started it (D7), no log call can leak a key, the scan does
 * not use QUERY_ALL_PACKAGES, only screens change permissions (D6), and every string key the screens use exists. The scanners are
 * tested on deliberate violations so that they cannot pass by finding nothing.
 */
class SourceScansTest {
    private val root = File("src/main/kotlin")
    private val sources: List<File> = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun code(f: File): String = code(f.readText())

    /** The text without comments (a rule is about code, and the comments explain the rules). */
    private fun code(text: String): String {
        val noBlock = Regex("/\\*[\\s\\S]*?\\*/").replace(text, "")
        return noBlock.lines().joinToString("\n") { it.substringBefore("//") }
    }

    /** The overlay windows (A9) are built from platform views: they are the one place a platform `Button` and `TextView` are allowed, checked by `OverlayScansTest`. */
    private fun inOverlay(f: File) = rel(f).startsWith("dev/updraft/android/overlay/")

    /**
     * The tile service reads the `action` of the two fixed kill intents (never an extra, never data), and the notification builder only builds
     * outgoing ones; `KillSurfacesTest` pins both.
     */
    private fun killIntentFile(f: File, word: String) =
        (rel(f) == "dev/updraft/android/UpdraftTileService.kt" && word in setOf("intent", "getAction")) ||
            (rel(f) == "dev/updraft/android/service/KillNotifications.kt" && word == "intent") ||
            // The microphone service reads only the `action` of an intent that Updraft's own process built; `VoiceServiceTest` pins that it reads nothing more.
            (rel(f) == "dev/updraft/android/VoiceService.kt" && word in setOf("intent", "getAction")) ||
            // The same for the screen-recording service (A12): it reads the `action` of an intent that Updraft's own process built, behind a one-time permit.
            (rel(f) == "dev/updraft/android/RecordingService.kt" && word in setOf("intent", "getAction"))

    private fun rel(f: File) = f.invariantSeparatorsPath.substringAfter("src/main/kotlin/")

    // ---------- every control through Controls.kt ----------

    private val rawControls = listOf(
        Regex("""\b(Button|OutlinedButton|TextButton|FilledTonalButton|IconButton|Switch|Checkbox|RadioButton|Slider|TextField|OutlinedTextField|OutlinedSecureTextField|BasicTextField|DropdownMenu|FloatingActionButton)\s*\("""),
        Regex("""\.(clickable|combinedClickable|toggleable|selectable|triStateToggleable|pointerInput)\s*[({]"""),
    )

    private fun rawControlUses(text: String): List<String> = rawControls.flatMap { r -> r.findAll(code(text)).map { it.value }.toList() }

    @Test fun noScreenUsesARawControlOnlyControlsKtDoes() {
        assertTrue(sources.size > 15)
        val bad = sources.filter { rel(it) != "dev/updraft/android/ui/Controls.kt" && !inOverlay(it) }.flatMap { f -> rawControlUses(f.readText()).map { "${rel(f)}: $it" } }
        assertEquals(emptyList<String>(), bad)
        assertTrue(rawControlUses(File("src/main/kotlin/dev/updraft/android/ui/Controls.kt").readText()).isNotEmpty())
    }

    @Test fun theControlScannerFindsEachRawControl() {
        for (bad in listOf("Button(onClick = {}) {}", "x.clickable { }", "Switch(checked = true, onCheckedChange = null)", "Modifier.toggleable(value = a) {}", "OutlinedTextField(v, {})", "IconButton(onClick = f) {}")) {
            assertTrue(bad, rawControlUses(bad).isNotEmpty())
        }
        assertEquals(emptyList<String>(), rawControlUses("UButton(label, onClick)\nUSwitchRow(a, b)"))
    }

    // ---------- model text ----------

    private val richText = listOf(
        "AnnotatedString", "buildAnnotatedString", "LinkAnnotation", "UrlAnnotation", "ClickableText", "SpanStyle", "ParagraphStyle", "withStyle", "Linkify",
        "Html.", "fromHtml", "HtmlCompat", "Markdown", "markdown", "WebView", "AndroidView", "TextView", "Spannable", "autoLink", "LocalUriHandler", "openUri",
    )

    private fun richTextUses(text: String): List<String> = code(text).let { c -> richText.filter { c.contains(it) } }

    @Test fun noSourceRendersAnythingButPlainText() {
        val bad = sources.filter { !inOverlay(it) }.flatMap { f -> richTextUses(f.readText()).map { "${rel(f)}: $it" } }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun theRichTextScannerFindsEachConstruct() {
        for (bad in listOf("val a = AnnotatedString(x)", "buildAnnotatedString { }", "LinkAnnotation.Url(u)", "Html.fromHtml(s)", "Linkify.addLinks(t, 1)", "WebView(ctx)", "ClickableText(t)", "uri.openUri(x)")) {
            assertTrue(bad, richTextUses(bad).isNotEmpty())
        }
        assertEquals(emptyList<String>(), richTextUses("// AnnotatedString is banned\nText(text = isolate(s))"))
    }

    @Test fun textFromAModelOrAnotherAppIsDrawnOnlyByModelTextOrTheAnswerView() {
        // The places that draw such text: ModelText (plain Text of a plain String), AnswerView (the same through ModelText and one heading Text).
        val callers = sources.filter { Regex("""\bModelText\(""").containsMatchIn(code(it)) }.map { rel(it) }.toSet()
        // A13 adds the workflow screens: names, steps and labels may come from a file someone else wrote.
        assertEquals(setOf("dev/updraft/android/ui/Common.kt", "dev/updraft/android/ui/Answer.kt", "dev/updraft/android/ui/AppsPanel.kt", "dev/updraft/android/ui/WorkflowsScreen.kt"), callers)
        val common = code(File("src/main/kotlin/dev/updraft/android/ui/Common.kt"))
        assertTrue(common.contains("text = isolate(text)"))
        val answer = code(File("src/main/kotlin/dev/updraft/android/ui/Answer.kt"))
        assertTrue(answer.contains("b.lines.single()") && answer.contains("AnswerBlocks.parse"))
    }

    // ---------- D7: nothing outside the screens can start a change ----------

    @Test fun noClassReadsTheIntentThatStartedIt() {
        val reading = listOf("intent", "getIntent", "onNewIntent", "getStringExtra", "getExtras", "extras", "getData(", "intent.data", "handleIntent", "getAction")
        val bad = sources.flatMap { f ->
            val c = code(f)
            // Outgoing intents (the two system screens) are built in data/System.kt, and the hand-off catalogue's in service/DeviceActuators.kt; reading one is the rule.
            reading.filter { w -> Regex("""(?<![A-Za-z_])${Regex.escape(w)}""").containsMatchIn(c) && !(rel(f).endsWith("data/System.kt") && (w == "getAction")) && !killIntentFile(f, w) && !(rel(f).endsWith("service/DeviceActuators.kt") && w == "intent") }.map { "${rel(f)}: $it" }
        }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun theShellDeclaresNoIntentFilterBeyondTheLauncherAndTheTwoSystemOnes() {
        // `<queries>` (phase C4) lists intents for the package manager to resolve; it declares no component and no filter, and ManifestSurfaceTest lists it
        val manifest = File("src/main/AndroidManifest.xml").readText().replace(Regex("(?s)<queries>.*?</queries>"), "")
        assertEquals(3, Regex("<intent-filter>").findAll(manifest).count())
        assertTrue(!manifest.contains("<data"))
    }

    @Test fun onlyTheShellAndTheScreensUseTheController() {
        val users = sources.filter { Regex("""\bAppController\b""").containsMatchIn(code(it)) }.map { rel(it) }
        for (u in users) assertTrue(u, u.startsWith("dev/updraft/android/ui/") || u.startsWith("dev/updraft/android/model/") || u == "dev/updraft/android/MainActivity.kt")
        for (service in listOf("UpdraftAccessibilityService.kt", "UpdraftTileService.kt")) {
            val c = code(File("src/main/kotlin/dev/updraft/android/$service"))
            assertTrue(service, !c.contains("AppController") && !c.contains("policy") && !c.contains("Settings"))
        }
    }

    @Test fun thePermissionMutatorsAreCalledFromTheAppsPanelAndTheControllerOnly() {
        val mutators = listOf("toggleApp(", "toggleCap(", "allowRecommended(", "revokeTap(", "markSensitive(", "toggleDevice(")
        val callers = sources.filter { f -> rel(f) != "dev/updraft/android/model/AppController.kt" && mutators.any { code(f).contains(it) } }.map { rel(it) }
        assertEquals(listOf("dev/updraft/android/ui/AppsPanel.kt"), callers)
        // The Blocked card and the answer view have no way to grant.
        for (f in listOf("Home.kt", "Answer.kt")) {
            val c = code(File("src/main/kotlin/dev/updraft/android/ui/$f"))
            assertTrue(f, mutators.none { c.contains(it) } && !c.contains("setApp(") && !c.contains("setCap("))
        }
    }

    @Test fun theBlockedInfoHoldsAMessageAndAnAppAndNothingElse() {
        assertEquals(setOf("message", "app"), dev.updraft.android.model.BlockedInfo::class.java.declaredFields.map { it.name }.filter { !it.startsWith("$") }.toSet())
    }

    // ---------- privacy and the scan ----------

    @Test fun noLoggingAnywhere() {
        val banned = listOf("android.util.Log", "Log.d(", "Log.i(", "Log.w(", "Log.e(", "Log.v(", "println(", "printStackTrace", "System.out", "System.err", "Timber")
        val bad = sources.flatMap { f -> banned.filter { code(f).contains(it) }.map { "${rel(f)}: $it" } }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun theScanNeverListsAllPackages() {
        val banned = listOf("getInstalledApplications", "getInstalledPackages", "QUERY_ALL_PACKAGES", "queryAllPackages", "getPackagesHoldingPermissions")
        for (f in sources) for (b in banned) assertTrue("${rel(f)} uses $b", !code(f).contains(b))
        assertTrue(code(File("src/main/kotlin/dev/updraft/android/data/Scanner.kt")).contains("queryIntentActivities"))
    }

    @Test fun noKeyIsPutInSettingsOrOnTheScreenOfDiagnostics() {
        val diag = code(File("src/main/kotlin/dev/updraft/android/ui/DiagnosticsScreen.kt"))
        assertTrue(!diag.contains("keyFor") && !diag.contains("sessionKeys"))
        val ctl = code(File("src/main/kotlin/dev/updraft/android/model/AppController.kt"))
        val diagFn = ctl.substringAfter("fun diagnostics(").substringBefore("companion object")
        assertTrue(!diagFn.contains("sessionKeys[") && !diagFn.contains("keyFor") && diagFn.contains("sessionKeys.size"))
    }

    // ---------- strings ----------

    private fun keysUsed(): Set<String> {
        val out = HashSet<String>()
        val en = NativeStrings.english
        val literal = Regex("""\bt\(\s*"([a-zA-Z0-9.:\-]+)"""")
        for (f in sources) {
            val c = code(f)
            literal.findAll(c).forEach { out.add(it.groupValues[1]) }
            Regex("""\bt\(\s*"([a-zA-Z0-9.:\-]*)\$""").findAll(c).forEach { m ->
                // a built key: expand the dynamic part by the set of keys of the catalog that start with the fixed part
                val prefix = m.groupValues[1]
                val matches = en.keys.filter { it.startsWith(prefix) }
                assertTrue("no key starts with $prefix (${rel(f)})", matches.isNotEmpty())
            }
        }
        return out
    }

    @Test fun everyStringKeyTheScreensUseExistsInEnglish() {
        val en = NativeStrings.english
        val used = keysUsed()
        assertTrue(used.size > 120)
        val missing = used.filter { it !in en }
        assertEquals(emptyList<String>(), missing)
    }

    @Test fun everyBuiltKeyHasAnEntryForEachValueItCanTake() {
        val en = NativeStrings.english
        for (cap in dev.updraft.core.policy.Cap.entries) for (k in listOf("caps.${cap.id}.label", "n.caps.${cap.id}.desc")) assertTrue(k, k in en)
        for (g in dev.updraft.core.policy.AppGroup.entries.filter { it.id != "sensitive" }) assertTrue(g.id, "n.group.${g.id}" in en)
        for (m in dev.updraft.core.gate.Mode.entries) for (k in listOf("ui.mode.${m.id}", "n.mode.${m.id}.title")) assertTrue(k, k in en)
        for (t in dev.updraft.core.settings.THEMES) assertTrue(t, "settings.theme.$t" in en)
        for (d in listOf("microphone", "screenCapture")) assertTrue(d, "device.$d.label" in en)
        for (c in dev.updraft.core.policy.Caps.highRisk) assertTrue(c.id, "apps.ask.${c.id}" in en)
        for (k in listOf("app", "flavor", "android", "device", "language", "direction", "theme", "provider", "mode", "askLevel", "keysInMemory", "vault", "keyLock", "control", "microphone", "appsFound", "appsEnabled", "disclosure", "activityEntries")) assertTrue(k, "n.diag.$k" in en)
        for (o in listOf("ran", "failed", "planned", "refused", "declined", "contained", "granted", "revoked")) assertTrue(o, "apps.out.$o" in en)
        for (i in 1..5) assertTrue("settings.tips.$i" in en)
    }
}
