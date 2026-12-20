package dev.updraft.core.offline

import dev.updraft.core.wake.ModelLock
import java.net.URI
import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** What a pack is for (docs/NATIVE-APPS-SPEC.md 4.7 and 4.15). The lock file names them `offline`, `whisper` and `vad`. */
enum class PackKind(val key: String) { LLM("offline"), WHISPER("whisper"), VAD("vad") }

/** One file of a pack: where it comes from, how big it is and the SHA-256 it must have. Nothing is trusted until the bytes match [sha256]. */
data class PackFile(val file: String, val url: String, val bytes: Long, val sha256: String) {
    val host: String get() = URI(url).host.orEmpty()
}

/**
 * A pinned pack of model files, as `android/app/models.lock.json` lists it (the owner pins it after reading the licence). [license] and [licenseNote] are
 * shown before anything is downloaded. A pack is never fetched by the build; it is downloaded only when the person taps Download (see [DownloadRequest]).
 */
data class Pack(val id: String, val kind: PackKind, val label: String, val license: String, val licenseNote: String, val files: List<PackFile>) {
    val totalBytes: Long get() = files.sumOf { it.bytes }
    val hosts: List<String> get() = files.map { it.host }.distinct()

    /** SHA-256 over the files' names and hashes: one value that stands for exactly this pack, for the evaluation record. */
    val fingerprint: String
        get() = Hashes.sha256Hex(files.sortedBy { it.file }.joinToString("\n") { "${it.file}:${it.sha256}:${it.bytes}" }.toByteArray(Charsets.UTF_8))
}

object Hashes {
    private const val DIGITS = "0123456789abcdef"

    fun sha256Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun hex(d: ByteArray): String {
        val sb = StringBuilder(d.size * 2)
        for (b in d) { val v = b.toInt() and 0xFF; sb.append(DIGITS[v shr 4]).append(DIGITS[v and 0xF]) }
        return sb.toString()
    }

    fun isHex64(s: String): Boolean = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }
}

/** The packs of the lock file that are well formed, and why each other entry was dropped. */
class PackManifest(val packs: List<Pack>, val problems: List<String>) {
    fun find(id: String): Pack? = packs.firstOrNull { it.id == id }
    fun ofKind(kind: PackKind): List<Pack> = packs.filter { it.kind == kind }

    companion object {
        /** No single file of a pack may be larger than this; a number above it is a typo or an attack, not a model for a phone. */
        const val MAX_FILE_BYTES = 6L * 1024 * 1024 * 1024
        const val MAX_FILES = 8

        val EMPTY = PackManifest(emptyList(), emptyList())

        private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
        private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

        private fun plainPath(s: String): Boolean {
            if (s.isEmpty() || s.length > 120) return false
            return s.split('/').all { p -> p.isNotEmpty() && p != "." && p != ".." && p.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '-' || it == '_' } }
        }

        private fun plainId(s: String): Boolean = s.length in 1..40 && s.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }

        /** An address the person's phone may be sent to: https, a host name (no address literal, no user, no port other than 443), no fragment. */
        fun httpsUrl(u: String): Boolean {
            if (u.length > 400 || u.any { it.code < 0x21 || it.code > 0x7e }) return false
            val uri = try { URI(u) } catch (_: Exception) { return false }
            if (uri.scheme != "https" || uri.rawUserInfo != null || uri.fragment != null) return false
            if (uri.port != -1 && uri.port != 443) return false
            val host = uri.host ?: return false
            if (host.isEmpty() || !host.contains('.') || host.all { it.isDigit() || it == '.' } || host.startsWith('[')) return false
            return host.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '-' }
        }

        /** Reads the three pack entries of the lock file. An entry that is `null`, absent or not well formed is not offered; the reason of the last kind is in [problems]. */
        fun parse(lockText: String?): PackManifest {
            val models = ModelLock.parse(lockText) ?: return EMPTY
            val packs = ArrayList<Pack>()
            val problems = ArrayList<String>()
            for (kind in PackKind.entries) {
                val e = models[kind.key]
                if (e == null || e is JsonNull) continue
                val entries = if (e is JsonArray) e.toList() else listOf(e)
                for ((i, one) in entries.withIndex()) {
                    val r = pack(kind, one)
                    if (r.first != null) packs.add(r.first!!) else problems.add("${kind.key}[$i]: ${r.second}")
                }
            }
            val dup = packs.groupBy { it.id }.filter { it.value.size > 1 }.keys
            if (dup.isNotEmpty()) return PackManifest(packs.filter { it.id !in dup }, problems + dup.map { "duplicate id $it" })
            return PackManifest(packs, problems)
        }

        private fun pack(kind: PackKind, e: JsonElement): Pair<Pack?, String> {
            val o = e.obj() ?: return null to "not an object"
            val id = o["id"].str() ?: return null to "no id"
            if (!plainId(id)) return null to "bad id"
            val label = o["label"].str()?.trim().orEmpty()
            if (label.isEmpty() || label.length > 80) return null to "label"
            val license = o["license"].str()?.trim().orEmpty()
            if (license.isEmpty() || license.length > 60) return null to "a pack must name its licence"
            val note = o["licenseNote"].str()?.trim().orEmpty()
            if (note.length > 600) return null to "licenseNote"
            val arr = o["files"] as? JsonArray ?: return null to "no files"
            if (arr.isEmpty() || arr.size > MAX_FILES) return null to "files"
            val files = ArrayList<PackFile>()
            for (f in arr) {
                val fo = f.obj() ?: return null to "file is not an object"
                val name = fo["file"].str() ?: return null to "file name"
                val url = fo["url"].str() ?: return null to "file url"
                val bytes = fo["bytes"].num() ?: return null to "file bytes"
                val sha = fo["sha256"].str() ?: return null to "file sha256"
                if (!plainPath(name)) return null to "file name $name"
                if (!httpsUrl(url)) return null to "url of $name is not an https address"
                if (bytes != Math.rint(bytes) || bytes < 1 || bytes > MAX_FILE_BYTES) return null to "size of $name"
                if (!Hashes.isHex64(sha)) return null to "sha256 of $name"
                files.add(PackFile(name, url, bytes.toLong(), sha))
            }
            if (files.map { it.file }.toSet().size != files.size) return null to "duplicate file"
            return Pack(id, kind, label, license, note, files) to ""
        }
    }
}
