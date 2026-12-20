package dev.updraft.core.wake

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** One pinned model file: a name relative to the model folder and the SHA-256 of its bytes (docs/NATIVE-APPS-SPEC.md 1.3: `models.lock.json`). */
data class ModelFile(val file: String, val sha256: String)

/** The three files of the openWakeWord pipeline and the phrase the head was trained for. */
data class WakeModelSet(val phrase: String, val mel: ModelFile, val embedding: ModelFile, val head: ModelFile) {
    val files: List<ModelFile> get() = listOf(mel, embedding, head)
}

/** What the lock file and the files on the phone say about the wake word. Only [Ready] lets anything be built. */
sealed interface WakeModelStatus {
    /** No wake-word entry in the lock file (or no lock file): the setting does not exist. The state of the build until the owner supplies a model. */
    data object Absent : WakeModelStatus

    /** The lock file is there but does not describe three well-formed files. Treated like [Absent]. */
    data class Invalid(val reason: String) : WakeModelStatus

    /** The lock lists the set but a file is not on the phone. */
    data class Missing(val file: String) : WakeModelStatus

    /** A file's SHA-256 is not the one in the lock file: the file is never loaded. */
    data class Mismatch(val file: String) : WakeModelStatus

    data class Ready(val set: WakeModelSet) : WakeModelStatus
}

/**
 * `android/app/models.lock.json` (schema 1): `{"schema":1,"models":{"wakeword":null,"vad":null,"whisper":null,"offline":null}}`. A model is listed
 * only once the owner has supplied it; `wakeword` then holds `{"phrase":..., "mel":{"file","sha256"}, "embedding":{...}, "head":{...}}`. Model files are
 * never fetched by the build; they are committed assets or downloaded by the person, and checked against this file before they are loaded.
 */
object ModelLock {
    const val SCHEMA = 1

    private fun hex64(s: String): Boolean = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }

    /** A relative path of plain segments: letters, digits, dot, dash, underscore; no empty segment, no `.` or `..`, no leading slash. */
    private fun plainPath(s: String): Boolean {
        if (s.isEmpty() || s.length > 120) return false
        val parts = s.split('/')
        return parts.all { p -> p.isNotEmpty() && p != "." && p != ".." && p.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '-' || it == '_' } }
    }

    private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Names of the models the lock file lists, whatever their state (the entries of later phases use the same file). */
    fun parse(text: String?): JsonObject? {
        if (text.isNullOrBlank()) return null
        val root = try { Json.parseToJsonElement(text) } catch (_: Exception) { return null }.obj() ?: return null
        val schema = (root["schema"] as? JsonPrimitive)?.doubleOrNull
        if (schema != SCHEMA.toDouble()) return null
        return root["models"].obj()
    }

    private fun file(e: JsonElement?): ModelFile? {
        val o = e.obj() ?: return null
        val f = o["file"].str() ?: return null
        val h = o["sha256"].str() ?: return null
        if (!plainPath(f) || !hex64(h)) return null
        return ModelFile(f, h)
    }

    /** The wake-word entry: [WakeModelStatus.Absent] when there is none, [WakeModelStatus.Invalid] when it is not three pinned files, else null and the set. */
    fun wakeEntry(text: String?): Pair<WakeModelStatus?, WakeModelSet?> {
        val models = parse(text) ?: return WakeModelStatus.Absent to null
        val entry = models["wakeword"]
        if (entry == null || entry is JsonNull) return WakeModelStatus.Absent to null
        val o = entry.obj() ?: return WakeModelStatus.Invalid("not an object") to null
        val phrase = o["phrase"].str()?.trim().orEmpty()
        if (phrase.isEmpty() || phrase.length > 40) return WakeModelStatus.Invalid("phrase") to null
        val mel = file(o["mel"]) ?: return WakeModelStatus.Invalid("mel") to null
        val emb = file(o["embedding"]) ?: return WakeModelStatus.Invalid("embedding") to null
        val head = file(o["head"]) ?: return WakeModelStatus.Invalid("head") to null
        if (setOf(mel.file, emb.file, head.file).size != 3) return WakeModelStatus.Invalid("duplicate file") to null
        return null to WakeModelSet(phrase, mel, emb, head)
    }
}

/** Where the model files come from (app assets, or a folder the person downloaded into). */
interface WakeModelSource {
    /** The text of `models.lock.json`, or null when there is none. */
    fun lock(): String?

    /** The bytes of a model file named in the lock, or null when it is not there. */
    fun read(file: String): ByteArray?
}

object WakeModels {
    private const val DIGITS = "0123456789abcdef"

    fun sha256(bytes: ByteArray): String {
        val d = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(d.size * 2)
        for (b in d) { val v = b.toInt() and 0xFF; sb.append(DIGITS[v shr 4]).append(DIGITS[v and 0xF]) }
        return sb.toString()
    }

    /** Checks the lock file against the files. Every file is hashed; one that differs is [WakeModelStatus.Mismatch] and is never handed on. */
    fun status(source: WakeModelSource): WakeModelStatus {
        val (early, set) = ModelLock.wakeEntry(source.lock())
        if (early != null || set == null) return early ?: WakeModelStatus.Absent
        for (f in set.files) {
            val bytes = source.read(f.file) ?: return WakeModelStatus.Missing(f.file)
            if (sha256(bytes) != f.sha256) return WakeModelStatus.Mismatch(f.file)
        }
        return WakeModelStatus.Ready(set)
    }
}
