package dev.updraft.core.offline

import dev.updraft.core.provider.HostedHttp
import dev.updraft.core.provider.TlsOverride
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The request to download a pack. Like the request to record the screen it can be made only by [fromTouch], and a source scan allows that call
 * only in the screens of the app: a model reply, a screen, an intent, a workflow, a notification or the voice code cannot make one. It holds nothing but
 * the id of a pack; what is downloaded, from where and with which hash is decided by the pinned manifest, never by the request.
 */
class DownloadRequest private constructor(val packId: String) {
    override fun toString(): String = "DownloadRequest($packId)"

    companion object {
        /** The person tapped Download for this pack in Updraft's own screen. */
        fun fromTouch(packId: String): DownloadRequest = DownloadRequest(packId)
    }
}

/** App-private storage for packs: one folder per pack. Nothing here is a path the manifest or a model could choose. */
interface PackStore {
    /** The final place of a file of a pack. */
    fun fileFor(packId: String, file: String): File

    /** Where a download is written until its hash has been checked. */
    fun partFor(packId: String, file: String): File
    fun installedFiles(packId: String): List<String>

    /** Removes everything of the pack: its files and its half-written parts. */
    fun delete(packId: String): Boolean
    fun freeBytes(): Long
}

/** [root] is the app's private folder (`noBackupFilesDir/packs`): not shared, not backed up. A name that would leave the folder is refused. */
class FilePackStore(private val root: File) : PackStore {
    private val base: File get() = root.also { it.mkdirs() }.canonicalFile

    private fun inside(f: File, within: File = base): File {
        val c = f.canonicalFile
        if (!c.path.startsWith(within.canonicalFile.path + File.separator)) throw IOException("outside the pack folder")
        return c
    }

    private fun packDir(packId: String): File = inside(File(base, packId))

    override fun fileFor(packId: String, file: String): File = inside(File(packDir(packId), file), packDir(packId))
    override fun partFor(packId: String, file: String): File = inside(File(packDir(packId), "$file.part"), packDir(packId))

    override fun installedFiles(packId: String): List<String> {
        val d = inside(File(base, packId))
        if (!d.isDirectory) return emptyList()
        return d.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") }.map { it.relativeTo(d).invariantSeparatorsPath }.sorted().toList()
    }

    override fun delete(packId: String): Boolean {
        val d = inside(File(base, packId))
        return !d.exists() || d.deleteRecursively()
    }

    override fun freeBytes(): Long = base.usableSpace
}

/** One reply of a server: a stream of bytes, and the length it announced when it did. */
class FetchResponse(val body: InputStream, val length: Long?, private val close: () -> Unit = {}) : AutoCloseable {
    override fun close() = close.invoke()
}

/** Gets the bytes of one https address. The implementation refuses anything else. */
fun interface PackFetcher {
    @Throws(IOException::class)
    fun open(url: String): FetchResponse
}

/**
 * The OkHttp fetcher: the hosted client (modern TLS only, so a cleartext connection cannot be made) with up to three redirects followed by hand, each one
 * checked to be https again. A redirect cannot change what is accepted: the bytes must still have the pinned size and SHA-256.
 */
class HttpsPackFetcher(tls: TlsOverride? = null, client: OkHttpClient? = null) : PackFetcher {
    private val http: OkHttpClient = (client ?: HostedHttp.client(tls)).newBuilder().readTimeout(120, TimeUnit.SECONDS).build()

    override fun open(url: String): FetchResponse {
        var next = url
        repeat(MAX_REDIRECTS + 1) {
            if (!PackManifest.httpsUrl(next)) throw IOException("Only https addresses are used.")
            val r = http.newCall(Request.Builder().url(next).header("Accept", "application/octet-stream").build()).execute()
            if (r.isRedirect) {
                val loc = r.header("Location")
                r.close()
                next = loc?.let { try { java.net.URI(next).resolve(it).toString() } catch (_: Exception) { null } } ?: throw IOException("A bad redirect.")
                return@repeat
            }
            if (!r.isSuccessful) { val code = r.code; r.close(); throw IOException("The server answered $code.") }
            val body = r.body
            return FetchResponse(body.byteStream(), body.contentLength().takeIf { it >= 0 }) { r.close() }
        }
        throw IOException("Too many redirects.")
    }

    private companion object { const val MAX_REDIRECTS = 3 }
}

enum class InstallRefusal {
    UNKNOWN_PACK, ALREADY_INSTALLED, NOT_ENOUGH_SPACE,

    /** The bytes are not the pinned bytes. The file is deleted and the pack is not installed. */
    HASH_MISMATCH,

    /** More or fewer bytes than the manifest pins. */
    SIZE_MISMATCH, NETWORK, STORAGE, CANCELLED,
}

sealed interface InstallResult {
    data class Installed(val pack: Pack) : InstallResult

    /** [file] names the file that failed, when one did; never a URL and never a byte of content. */
    data class Refused(val why: InstallRefusal, val file: String = "") : InstallResult
}

/** Where a pack stands on this phone. [Corrupt] is any file whose hash is not the pinned one, or that is missing. */
sealed interface PackStatus {
    data object NotInstalled : PackStatus
    data object Verified : PackStatus
    data class Corrupt(val file: String) : PackStatus
}

class PackInstaller(
    private val manifest: () -> PackManifest,
    private val store: PackStore,
    private val fetcher: PackFetcher,
    private val spaceMargin: Double = 1.1,
) {
    /**
     * Downloads every file of the pack named by [request], from the manifest's own addresses, into the store's part files. Each file is hashed as it
     * arrives and must end at exactly the pinned size and SHA-256: one byte over aborts the download, and a hash that differs deletes the file. Nothing
     * is moved to its final name until every file has passed, so a pack is either whole and verified or not there at all.
     */
    suspend fun install(request: DownloadRequest, progress: (done: Long, total: Long) -> Unit = { _, _ -> }): InstallResult {
        val pack = manifest().find(request.packId) ?: return InstallResult.Refused(InstallRefusal.UNKNOWN_PACK)
        if (status(pack) == PackStatus.Verified) return InstallResult.Refused(InstallRefusal.ALREADY_INSTALLED)
        if (store.freeBytes() < (pack.totalBytes * spaceMargin).toLong()) return InstallResult.Refused(InstallRefusal.NOT_ENOUGH_SPACE)
        store.delete(pack.id)
        var done = 0L
        try {
            for (f in pack.files) {
                val part = store.partFor(pack.id, f.file)
                part.parentFile?.mkdirs()
                val r = download(f, part) { n -> done += n; progress(done, pack.totalBytes) }
                if (r != null) { store.delete(pack.id); return InstallResult.Refused(r, f.file) }
            }
            for (f in pack.files) {
                val to = store.fileFor(pack.id, f.file)
                to.parentFile?.mkdirs()
                if (!store.partFor(pack.id, f.file).renameTo(to)) { store.delete(pack.id); return InstallResult.Refused(InstallRefusal.STORAGE, f.file) }
            }
        } catch (e: CancellationException) {
            store.delete(pack.id)
            throw e
        } catch (e: IOException) {
            store.delete(pack.id)
            return InstallResult.Refused(InstallRefusal.STORAGE)
        }
        return InstallResult.Installed(pack)
    }

    private suspend fun download(f: PackFile, part: File, onBytes: (Long) -> Unit): InstallRefusal? {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        try {
            fetcher.open(f.url).use { resp ->
                if (resp.length != null && resp.length != f.bytes) return InstallRefusal.SIZE_MISMATCH
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = resp.body.read(buf)
                        if (n < 0) break
                        count += n
                        if (count > f.bytes) return InstallRefusal.SIZE_MISMATCH
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        onBytes(n.toLong())
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            return if (part.parentFile?.canWrite() == false) InstallRefusal.STORAGE else InstallRefusal.NETWORK
        }
        if (count != f.bytes) return InstallRefusal.SIZE_MISMATCH
        if (Hashes.hex(digest.digest()) != f.sha256) return InstallRefusal.HASH_MISMATCH
        return null
    }

    /** Hashes every file again. Called before a pack is loaded: a file that was swapped or damaged after it was installed is never handed to a runtime. */
    fun status(pack: Pack): PackStatus {
        if (store.installedFiles(pack.id).isEmpty()) return PackStatus.NotInstalled
        for (f in pack.files) {
            val file = store.fileFor(pack.id, f.file)
            if (!file.isFile || file.length() != f.bytes) return PackStatus.Corrupt(f.file)
            if (sha256(file) != f.sha256) return PackStatus.Corrupt(f.file)
        }
        return PackStatus.Verified
    }

    fun delete(pack: Pack): Boolean = store.delete(pack.id)

    private fun sha256(file: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { s ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = s.read(buf); if (n < 0) break; d.update(buf, 0, n) }
        }
        return Hashes.hex(d.digest())
    }
}
