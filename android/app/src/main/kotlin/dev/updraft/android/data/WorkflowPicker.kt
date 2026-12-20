package dev.updraft.android.data

import android.content.Context
import android.net.Uri
import dev.updraft.android.model.WorkflowFilePort
import dev.updraft.core.workflow.WorkflowFileText
import dev.updraft.core.workflow.WorkflowResult
import java.io.IOException

/**
 * Export and import of a workflow through the system's document pickers (Storage Access Framework, docs/NATIVE-APPS-SPEC.md 4.11). Both start only from
 * a button of Updraft's own screen, and the person chooses the file in the system's picker: Updraft holds no storage permission, never browses, and gets
 * the one document the person picked. What is read is text of at most 100,000 bytes and goes to the codec, which validates it and re-writes it; the file
 * is never opened with another app and nothing in it can start anything. The activity that is on screen gives this object its two launchers.
 */
class WorkflowPicker(private val context: Context) : WorkflowFilePort {
    @Volatile var exportLauncher: ((String) -> Unit)? = null
    @Volatile var importLauncher: (() -> Unit)? = null

    private var pendingText: String? = null
    private var pendingImport: ((WorkflowResult<String>?) -> Unit)? = null

    override fun export(suggestedName: String, text: String) {
        val launch = exportLauncher ?: return
        pendingText = text
        launch(suggestedName)
    }

    /** The picker answered with the place the person chose, or null. */
    fun onExportUri(uri: Uri?) {
        val text = pendingText
        pendingText = null
        if (uri == null || text == null) return
        try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        } catch (_: IOException) {
            // The picker's own provider failed; there is nothing to repair here and nothing was kept.
        } catch (_: SecurityException) {
        }
    }

    override fun import(onText: (WorkflowResult<String>?) -> Unit) {
        val launch = importLauncher
        if (launch == null) { onText(null); return }
        pendingImport = onText
        launch()
    }

    /** The picker answered with the one document the person chose, or null. */
    fun onImportUri(uri: Uri?) {
        val done = pendingImport
        pendingImport = null
        if (done == null) return
        if (uri == null) { done(null); return }
        val result: WorkflowResult<String> = try {
            context.contentResolver.openInputStream(uri)?.use { WorkflowFileText.read(it) } ?: WorkflowResult.Failed(dev.updraft.core.workflow.WorkflowError.NotJson)
        } catch (_: IOException) {
            WorkflowResult.Failed(dev.updraft.core.workflow.WorkflowError.NotJson)
        } catch (_: SecurityException) {
            WorkflowResult.Failed(dev.updraft.core.workflow.WorkflowError.NotJson)
        }
        done(result)
    }
}
