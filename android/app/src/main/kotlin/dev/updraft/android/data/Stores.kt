package dev.updraft.android.data

import dev.updraft.core.audit.AuditEntry
import dev.updraft.core.audit.AuditStore
import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/** One small text file in app-private storage (spec 7.4: settings are one JSON file). Written through a temporary file. */
interface TextStore {
    fun read(): String?
    fun write(text: String)
    fun delete()
}

class FileTextStore(private val file: File) : TextStore {
    override fun read(): String? = try { if (file.isFile) file.readText(Charsets.UTF_8) else null } catch (_: IOException) { null }

    override fun write(text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) throw IOException("could not write ${file.name}")
        }
    }

    override fun delete() {
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
    }
}

/**
 * The activity log on disk: a ring of JSON lines, newest last (spec 7.4: 1,000 lines). It holds what [AuditEntry] holds and
 * nothing more: no typed text, no private content (the privacy rule is in `auditDescribe`).
 */
class FileAuditStore(private val store: TextStore) : AuditStore {
    override fun read(): List<AuditEntry> = (store.read() ?: "").lineSequence().mapNotNull { parse(it) }.toList()

    override fun write(entries: List<AuditEntry>) {
        store.write(entries.joinToString("\n") { encode(it) })
    }

    override fun clear() = store.delete()

    companion object {
        fun encode(e: AuditEntry): String = JsonObject(
            mapOf(
                "t" to JsonPrimitive(e.t), "kind" to JsonPrimitive(e.kind), "surface" to JsonPrimitive(e.surface), "app" to JsonPrimitive(e.app),
                "verb" to JsonPrimitive(e.verb), "risk" to JsonPrimitive(e.risk), "outcome" to JsonPrimitive(e.outcome),
                "confirmed" to JsonPrimitive(e.confirmed), "code" to JsonPrimitive(e.code), "desc" to JsonPrimitive(e.desc),
            ),
        ).toString()

        fun parse(line: String): AuditEntry? {
            if (line.isBlank()) return null
            val o = try { Json.parseToJsonElement(line) as? JsonObject } catch (_: Exception) { null } ?: return null
            fun str(k: String): String = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""
            val t = (o["t"] as? JsonPrimitive)?.longOrNull ?: return null
            return AuditEntry(
                t = t, kind = str("kind").ifEmpty { "cmd" }, surface = str("surface").ifEmpty { "phone" }, app = str("app"), verb = str("verb"),
                risk = str("risk"), outcome = str("outcome").ifEmpty { "ran" }, confirmed = (o["confirmed"] as? JsonPrimitive)?.booleanOrNull == true,
                code = str("code"), desc = str("desc").take(200),
            )
        }
    }
}
