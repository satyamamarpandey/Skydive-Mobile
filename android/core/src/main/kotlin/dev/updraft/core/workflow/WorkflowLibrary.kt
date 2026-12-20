package dev.updraft.core.workflow

import java.util.Locale
import java.util.UUID

// The person's workflows (docs/NATIVE-APPS-SPEC.md 4.11): "stored as one JSON file per workflow in app-private storage, at most 30". The files are
// behind [WorkflowFiles]; the app's implementation uses `filesDir/workflows`, the tests use memory. A file that does not validate when it is read is
// ignored and never repaired: a damaged or edited file cannot turn into a workflow that runs.

interface WorkflowFiles {
    /** File names (the id, without extension). */
    fun names(): List<String>
    fun read(id: String): String?
    fun write(id: String, text: String)
    fun remove(id: String)
}

class MemoryWorkflowFiles : WorkflowFiles {
    private val files = java.util.TreeMap<String, String>()
    @Synchronized override fun names(): List<String> = files.keys.toList()
    @Synchronized override fun read(id: String): String? = files[id]
    @Synchronized override fun write(id: String, text: String) { files[id] = text }
    @Synchronized override fun remove(id: String) { files.remove(id) }
}

class WorkflowLibrary(
    private val files: WorkflowFiles,
    private val newId: () -> String = { UUID.randomUUID().toString().lowercase(Locale.ROOT) },
    private val wallMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()

    /** Every workflow that reads back clean, oldest first. The file name must be the workflow's own id. */
    fun list(): List<Workflow> = synchronized(lock) { all().sortedWith(compareBy({ it.createdAt }, { it.id })) }

    private fun all(): List<Workflow> {
        val out = ArrayList<Workflow>()
        for (n in files.names().take(WorkflowLimits.MAX_STORED * 2)) {
            val t = files.read(n) ?: continue
            val w = WorkflowCodec.decodeStored(t).okOrNull ?: continue
            if (w.id == n) out.add(w)
        }
        return out.take(WorkflowLimits.MAX_STORED)
    }

    fun workflow(id: String): Workflow? = list().firstOrNull { it.id == id }

    /** A new workflow of the person's own (recorded or edited in the app). The id is made here. */
    fun add(name: String, inputs: List<WorkflowInput>, steps: List<WorkflowStep>, platform: WorkflowPlatform = WorkflowPlatform.ANDROID): WorkflowResult<Workflow> = synchronized(lock) {
        if (all().size >= WorkflowLimits.MAX_STORED) return fail(WorkflowError.LibraryFull)
        store(Workflow(newId(), name, wallMs(), imported = false, platform = platform, inputs = inputs, steps = steps))
    }

    /** Replaces an existing workflow of the person's (an edit). Its imported mark stays: editing an imported file does not make it the person's. */
    fun update(w: Workflow): WorkflowResult<Workflow> = synchronized(lock) {
        val old = all().firstOrNull { it.id == w.id } ?: return fail(WorkflowError.NotFound)
        store(w.copy(imported = old.imported, createdAt = old.createdAt))
    }

    private fun store(w: Workflow): WorkflowResult<Workflow> = when (val r = WorkflowCodec.validate(w)) {
        is WorkflowResult.Failed -> r
        is WorkflowResult.Ok -> { files.write(r.value.id, WorkflowCodec.encode(r.value)); r }
    }

    fun delete(id: String) = synchronized(lock) { files.remove(id) }

    fun rename(id: String, name: String): WorkflowResult<Workflow> {
        val w = workflow(id) ?: return fail(WorkflowError.NotFound)
        return update(w.copy(name = name))
    }

    /** The canonical file for sharing. Imported workflows export as they are (still marked imported). */
    fun export(id: String): String? = workflow(id)?.let(WorkflowCodec::encode)

    /** A file the person chose. It is validated, marked imported and given a new id; it never replaces anything. */
    fun importFile(text: String): WorkflowResult<Workflow> = synchronized(lock) {
        if (all().size >= WorkflowLimits.MAX_STORED) return fail(WorkflowError.LibraryFull)
        when (val r = WorkflowCodec.decodeImport(text, newId(), wallMs())) {
            is WorkflowResult.Failed -> r
            is WorkflowResult.Ok -> store(r.value)
        }
    }
}
