package dev.updraft.android.workflow

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scans of `app/src/main` for A13: where workflows can be started from, what the pickers use, and that the manifest was not touched for them. */
class WorkflowSourceScansTest {
    private val root = File("src/main/kotlin")
    private val sources = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    private fun code(f: File): String = f.readText().let { t -> Regex("/\\*[\\s\\S]*?\\*/").replace(t, "") }.lines().joinToString("\n") { it.substringBefore("//") }
    private fun rel(f: File) = f.invariantSeparatorsPath.substringAfter("src/main/kotlin/")

    @Test fun onlyTheContainerTheDeviceSessionAndTheServiceHostCallAWorkflowEntry() {
        // The container hands the screen's request to the host, the host starts the session, the session runs the agent. Nothing else has such a call.
        val starters = sources.filter { Regex("""\.runWorkflow\(|\.startWorkflow\(""").containsMatchIn(code(it)) }.map { rel(it) }.sorted()
        assertEquals(listOf("dev/updraft/android/AppContainer.kt", "dev/updraft/android/service/DeviceSession.kt", "dev/updraft/android/service/ServiceHost.kt"), starters)
    }

    @Test fun theActivityThatOpensThePickersReadsNothingFromTheIntentThatStartedIt() {
        val c = code(File("src/main/kotlin/dev/updraft/android/MainActivity.kt"))
        for (w in listOf("getIntent", "intent.", "getStringExtra", "extras", "onNewIntent", "getData(")) assertFalse(w, c.contains(w))
        assertTrue(c.contains("OpenDocument") && c.contains("CreateDocument"))
    }

    @Test fun thePickerAsksForNoPermissionAndBrowsesNothing() {
        val c = code(File("src/main/kotlin/dev/updraft/android/data/WorkflowPicker.kt"))
        for (w in listOf("READ_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE", "ACTION_OPEN_DOCUMENT_TREE", "getExternalStorage", "Environment.", "listFiles", "DocumentsContract", "takePersistableUriPermission")) assertFalse(w, c.contains(w))
        // One document in, one document out, and what comes in goes through the size limit and the codec.
        assertTrue(c.contains("WorkflowFileText.read"))
    }

    @Test fun theManifestStillHoldsNoStoragePermissionAndNoFileHandler() {
        // `<queries>` (phase C4) names the intents the hand-off catalogue builds, so the package manager may say who would handle them; it is not a handler
        val m = File("src/main/AndroidManifest.xml").readText().replace(Regex("(?s)<queries>.*?</queries>"), "")
        for (w in listOf("EXTERNAL_STORAGE", "MANAGE_DOCUMENTS", "android.intent.action.VIEW", "android.intent.action.SEND", "android.intent.action.EDIT", "mimeType", "<data")) assertFalse(w, m.contains(w))
    }

    @Test fun theWorkflowFilesLiveInAppPrivateStorageOnly() {
        val c = code(File("src/main/kotlin/dev/updraft/android/AppContainer.kt"))
        assertTrue(c.contains("File(context.filesDir, \"workflows\")"))
        val d = code(File("src/main/kotlin/dev/updraft/android/data/WorkflowFiles.kt"))
        for (w in listOf("externalCacheDir", "getExternalFilesDir", "Environment.", "MediaStore")) assertFalse(w, d.contains(w))
    }

    @Test fun theWorkflowScreenDrawsEveryNameAndStepThroughModelTextOrPlainFields() {
        val c = code(File("src/main/kotlin/dev/updraft/android/ui/WorkflowsScreen.kt"))
        assertTrue(c.contains("ModelText(wf.name)"))
        assertTrue(c.contains("ModelText(\"\${i + 1}. \${s.line}\")"))
        for (w in listOf("AnnotatedString", "Linkify", "WebView", "openUri", "clickable")) assertFalse(w, c.contains(w))
    }

    @Test fun noScreenOrModelStartsAWorkflowOnItsOwnOnCreationOrOnImport() {
        val m = code(File("src/main/kotlin/dev/updraft/android/model/WorkflowsModel.kt"))
        // The only call that reaches the service is the one inside `start`, which takes a WorkflowStart the screen made.
        assertEquals(1, Regex("""startWorkflow\(""").findAll(m).count())
        assertFalse(m.contains("WorkflowStart.touched"))
        val importBody = m.substringAfter("fun import()").substringBefore("\n}")
        assertFalse(importBody.contains("start("))
    }
}
