package dev.updraft.core.audit

import dev.updraft.core.commands.CommandArgs
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.ParsedLine
import dev.updraft.core.commands.Command
import dev.updraft.core.text.isTruthy
import dev.updraft.core.text.jsNum
import dev.updraft.core.text.jsString
import java.util.Locale
import kotlinx.serialization.json.JsonNull

/** The newest entries the log keeps (`MAX_ENTRIES` of js/audit.js). */
const val MAX_AUDIT_ENTRIES: Int = 300

/**
 * One line of the activity log. It never holds typed text or private content: [desc] comes from [auditDescribe]. The log is
 * local, is never put in a prompt and never leaves the device (A12, A15).
 */
data class AuditEntry(
    val t: Long,
    val kind: String = "cmd",
    val surface: String = "phone",
    val app: String = "",
    val verb: String = "",
    val risk: String = "",
    val outcome: String = "ran",
    val confirmed: Boolean = false,
    val code: String = "",
    val desc: String = "",
)

/** Where entries are kept. The Android store writes one private file; tests use [MemoryAuditStore]. */
interface AuditStore {
    fun read(): List<AuditEntry>

    fun write(entries: List<AuditEntry>)

    fun clear()
}

class MemoryAuditStore : AuditStore {
    private var entries: List<AuditEntry> = emptyList()
    override fun read(): List<AuditEntry> = entries
    override fun write(entries: List<AuditEntry>) { this.entries = entries }
    override fun clear() { entries = emptyList() }
}

/** The activity log: append, list newest first, clear. Never throws (a log must not stop a run). */
class AuditLog(private val store: AuditStore, private val max: Int = MAX_AUDIT_ENTRIES) {
    /** Appends one entry and keeps the newest [max]. Returns the entry, or null when the store failed. */
    fun record(entry: AuditEntry): AuditEntry? = try {
        store.write((store.read() + entry).takeLast(max))
        entry
    } catch (_: Exception) {
        null
    }

    /** Newest first. */
    fun list(app: String? = null, limit: Int = 50): List<AuditEntry> = try {
        val all = store.read().asReversed()
        (if (app != null) all.filter { it.app == app } else all).take(limit)
    } catch (_: Exception) {
        emptyList()
    }

    fun clear() {
        try {
            store.clear()
        } catch (_: Exception) {
            // nothing to clear
        }
    }
}

/**
 * One line for the log. Typed text is never stored (only its length), private (`sens`) targets are written as `[content]`,
 * and `say`, `note` and `answer` text is dropped (`auditDescribe` of js/audit.js). [verb] is the wire word, so a verb this
 * port does not know still gets its line.
 */
fun auditDescribe(verb: String?, args: CommandArgs?, target: Element? = null): String {
    val a = args ?: CommandArgs()
    val el = a.element ?: target
    val what = if (el == null) "" else {
        val role = el.json["role"].let { if (it == null) "undefined" else if (it is JsonNull) "null" else it.jsString() ?: "" }
        val shown = if (el.json["sens"].isTruthy()) "[content]" else (el.json["name"].jsString() ?: "").take(40)
        "$role \"$shown\""
    }
    return when (verb) {
        "tap" -> if (el != null) "Tap $what" else "Tap at ${jsNum(a.x)}, ${jsNum(a.y)}"
        "double" -> if (el != null) "Double-tap $what" else "Double-tap at ${jsNum(a.x)}, ${jsNum(a.y)}"
        "long" -> if (el != null) "Long-press $what" else "Long-press at ${jsNum(a.x)}, ${jsNum(a.y)}"
        "press" -> if (a.element != null) "Press $what" else "Press ${a.key ?: "undefined"}"
        "type" -> "Type ${(a.text ?: "").length} characters${if (el != null) " into $what" else ""}"
        "focus" -> "Focus $what"
        "scroll" -> "Scroll"
        "drag" -> "Swipe"
        "open" -> "Open ${(a.name ?: "").take(40)}"
        "say" -> "Say"
        "note" -> "Note"
        "answer" -> "Answer"
        "done" -> "Done"
        "device" -> a.device?.audit ?: "Device action"
        // Fixed words only: the text of a `scrollto`, the words of a `read` and the length of an `edit` are never written to the log.
        "edit" -> "Edit text"
        "scrollto" -> "Scroll to a place"
        "read" -> "Read aloud"
        null, "" -> ""
        else -> verb.take(1).uppercase(Locale.ROOT) + verb.drop(1)
    }
}

fun auditDescribe(cmd: ParsedLine?, target: Element? = null): String =
    if (cmd is Command) auditDescribe(cmd.verb.word, cmd.args, target) else ""
