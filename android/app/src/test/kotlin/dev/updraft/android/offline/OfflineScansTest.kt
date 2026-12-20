package dev.updraft.android.offline

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source scans for A15: a download starts from a tap and nowhere else, the runtimes are not in this build, and model files are never fetched by the build. */
class OfflineScansTest {
    private val root = File("src/main/kotlin")
    private val sources = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    private fun rel(f: File) = f.invariantSeparatorsPath.substringAfter("src/main/kotlin/")
    private fun code(text: String): String = Regex("/\\*[\\s\\S]*?\\*/").replace(text, "").lines().joinToString("\n") { it.substringBefore("//") }

    @Test fun aDownloadRequestIsMadeInTheOfflineSectionOnly() {
        val makers = sources.filter { code(it.readText()).contains("DownloadRequest.fromTouch(") }.map { rel(it) }
        assertEquals(listOf("dev/updraft/android/ui/OfflineSection.kt"), makers)
    }

    @Test fun onlyTheControllerCallsTheHostsDownloadAndNothingStartsOneInTheBackground() {
        val callers = sources.filter { Regex("""\.download\(""").containsMatchIn(code(it.readText())) }.map { rel(it) }
        assertEquals(listOf("dev/updraft/android/model/AppController.kt"), callers)
        val bad = listOf("WorkManager", "JobScheduler", "AlarmManager", "DownloadManager", "BroadcastReceiver")
        assertTrue(sources.none { f -> code(f.readText()).let { c -> bad.any { c.contains(it) } } })
    }

    @Test fun noOnDeviceRuntimeIsImportedAndOnlyTheNoneRuntimeImplementsTheInterface() {
        val hits = sources.filter { code(it.readText()).let { c -> c.contains("litertlm") || c.contains("ai.onnxruntime") || c.contains("com.microsoft.onnxruntime") } }.map { rel(it) }
        assertEquals(emptyList<String>(), hits)
        val impls = sources.filter { Regex(""":\s*OnDeviceRuntime\b|object\s*:\s*OnDeviceRuntime""").containsMatchIn(code(it.readText())) }.map { rel(it) }
        assertEquals(listOf("dev/updraft/android/offline/OfflineHost.kt"), impls)
    }

    @Test fun theBuildNeverFetchesAModelItOnlyCopiesTheLockFileAndTheRecordedScreens() {
        val gradle = File("build.gradle.kts").readText().lines().filter { !it.trim().startsWith("//") }.joinToString("\n")
        for (w in listOf("http:", "https:", "URL(", "openStream", "uri(")) assertFalse(w, gradle.contains(w))
        assertTrue(gradle.contains("copyTo(File(d, \"models.lock.json\")"))
    }

    @Test fun theOfflineCodeKeepsNoAudioAndNoSocketOfItsOwn() {
        val bad = listOf("okhttp3", "java.net.", "Socket", "AudioRecord", "MediaRecorder")
        val files = sources.filter { rel(it).startsWith("dev/updraft/android/offline/") }
        assertTrue(files.size >= 2)
        assertEquals(emptyList<String>(), files.flatMap { f -> code(f.readText()).let { c -> bad.filter { c.contains(it) }.map { "${rel(f)}: $it" } } })
    }

    @Test fun theHostHashesThePackBeforeItOpensTheModel() {
        val h = code(File("src/main/kotlin/dev/updraft/android/offline/OfflineHost.kt").readText())
        val open = h.indexOf("runtime.open(")
        assertTrue(open > 0)
        assertTrue(h.lastIndexOf("installer.status(p) != PackStatus.Verified", open) in 0 until open)
    }

    @Test fun theDownloadUsesTheTlsOnlyFetcherOverThePrivateFolder() {
        val c = code(File("src/main/kotlin/dev/updraft/android/AppContainer.kt").readText())
        assertTrue(c.contains("fetcher = HttpsPackFetcher()"))
        assertTrue(c.contains("File(context.noBackupFilesDir, \"packs\")"))
    }
}
