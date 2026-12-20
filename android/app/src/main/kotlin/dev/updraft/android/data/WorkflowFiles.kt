package dev.updraft.android.data

import dev.updraft.core.workflow.WorkflowFiles
import java.io.File
import java.io.IOException

/**
 * One JSON file per workflow in app-private storage (`filesDir/workflows/<id>.json`, spec 4.11). Only names that are valid ids are listed, read or
 * written, so a path can never leave the folder; a file is written through a temporary file. What is read back is validated by the library, which
 * ignores anything damaged or edited into something the format refuses.
 */
class FileWorkflowFiles(private val dir: File) : WorkflowFiles {
    private fun file(id: String): File? =
        if (id.isNotEmpty() && id.length <= 40 && id.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) File(dir, "$id.json") else null

    override fun names(): List<String> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile && it.name.endsWith(".json") }.map { it.name.removeSuffix(".json") }.filter { file(it) != null }.sorted()

    override fun read(id: String): String? = try {
        file(id)?.takeIf { it.isFile && it.length() <= 200_000 }?.readText(Charsets.UTF_8)
    } catch (_: IOException) { null }

    override fun write(id: String, text: String) {
        val f = file(id) ?: throw IOException("not a workflow id")
        dir.mkdirs()
        val tmp = File(dir, "$id.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(f)) {
            f.delete()
            if (!tmp.renameTo(f)) throw IOException("could not write the workflow")
        }
    }

    override fun remove(id: String) {
        file(id)?.delete()
        File(dir, "$id.tmp").takeIf { file(id) != null }?.delete()
    }
}
