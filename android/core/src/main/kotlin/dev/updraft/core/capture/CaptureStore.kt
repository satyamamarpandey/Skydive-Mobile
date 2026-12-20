package dev.updraft.core.capture

import java.io.File

enum class CaptureKind(val prefix: String, val ext: String, val mime: String) {
    SCREENSHOT("shot", "png", "image/png"),
    RECORDING("rec", "mp4", "video/mp4"),
}

class Capture(val kind: CaptureKind, val file: File, val createdAt: Long, val sharedAt: Long?)

/**
 * The one capture the person has made and not yet dealt with (docs/NATIVE-APPS-SPEC.md 4.12): a screenshot of their own command or a screen
 * recording. It lives only in the app-private cache folder [dir]; there is never more than one (a new capture deletes the old); it is never sent to a
 * model; and it is deleted when the person deletes it, [SHARED_GRACE_MS] after they shared it, [TTL_MS] after it was made if they never did, when
 * Updraft starts ([sweep]) and when the kill switch says revoke. [purge] is called on every tick of the runtime.
 *
 * The state is in memory on purpose: a new process finds a folder it does not know about and [sweep] empties it.
 */
class CaptureStore(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = TTL_MS,
    private val sharedGraceMs: Long = SHARED_GRACE_MS,
) {
    private var current: Capture? = null

    /** Empties the folder: whatever is in it belongs to a process that is gone. */
    @Synchronized
    fun sweep() {
        current = null
        dir.listFiles()?.forEach { it.delete() }
    }

    /** A new, empty path for a capture of [kind]. The previous capture is deleted first. */
    @Synchronized
    fun reserve(kind: CaptureKind): File {
        delete()
        dir.mkdirs()
        return File(dir, "${kind.prefix}-${clock()}.${kind.ext}")
    }

    /** The reserved file now holds a finished capture. */
    @Synchronized
    fun commit(kind: CaptureKind, file: File): Boolean {
        if (file.parentFile?.canonicalFile != dir.canonicalFile || !file.isFile || file.length() == 0L) { file.delete(); return false }
        current = Capture(kind, file, clock(), null)
        return true
    }

    @Synchronized
    fun pending(): Capture? { purge(); return current }

    /** The person shared it: it stays [SHARED_GRACE_MS] for the app that receives it to read, then it is deleted. */
    @Synchronized
    fun markShared(): Boolean {
        val c = current ?: return false
        current = Capture(c.kind, c.file, c.createdAt, clock())
        return true
    }

    @Synchronized
    fun delete() {
        current?.file?.delete()
        current = null
    }

    @Synchronized
    fun purge() {
        val c = current ?: return
        val now = clock()
        val shared = c.sharedAt
        val expired = if (shared != null) now - shared >= sharedGraceMs else now - c.createdAt >= ttlMs
        if (expired || !c.file.exists()) delete()
    }

    companion object {
        const val TTL_MS = 10 * 60_000L
        const val SHARED_GRACE_MS = 2 * 60_000L
    }
}
