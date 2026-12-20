package dev.updraft.android.offline

import android.content.Context
import dev.updraft.android.data.TextStore
import dev.updraft.core.offline.RecordedEvalScreens
import java.io.IOException

/** The evaluation's tasks and recorded screens, from the assets (the build copies `android/screens` there). Null when they are not in this build. */
class AssetEval(private val context: Context) {
    private fun text(path: String): String? = try { context.assets.open(path).use { String(it.readBytes(), Charsets.UTF_8) } } catch (_: IOException) { null }

    fun load(): EvalAssets? {
        val tasks = text("eval/tasks.json") ?: return null
        val ctx = text("eval/context.json") ?: return null
        return EvalAssets(tasks, RecordedEvalScreens(ctx) { id -> if (id.all { it.isLetterOrDigit() || it == '-' }) text("eval/screens/$id.json") else null })
    }
}

/** The evaluation record is one small file in app-private storage. */
class FileRecordSlot(private val store: TextStore) : RecordSlot {
    override fun read(): String? = store.read()
    override fun write(text: String) = try { store.write(text) } catch (_: IOException) { /* a full disk: the model stays a helper */ }
    override fun delete() = store.delete()
}
