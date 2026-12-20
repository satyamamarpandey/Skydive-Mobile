package dev.updraft.android.model

import dev.updraft.core.offline.DownloadRequest
import dev.updraft.core.offline.EvalRecord
import dev.updraft.core.offline.InstallResult
import dev.updraft.core.offline.OfflineRole
import dev.updraft.core.offline.Pack
import dev.updraft.core.offline.PackStatus
import dev.updraft.core.provider.ModelStream

/** One pack as the screen shows it: what it is, where it stands on this phone, and how its last evaluation went. */
class PackView(val pack: Pack, val status: PackStatus, val record: EvalRecord?)

/** What an evaluation came to, for one line on the screen. */
class EvalSummary(val passed: Int, val total: Int, val gatePassed: Boolean, val slowestMs: Long)

/**
 * The on-device model as the screens see it (A15, spec 4.15). Nothing is downloaded except by [download], which needs a [DownloadRequest] that only a tap in
 * Updraft's own screen can make. [visible] is false in a build with no runtime or with no pinned model: then the setting does not exist.
 */
interface OfflinePort {
    val visible: Boolean

    /** The pinned packs (the model, and the speech packs) with their state. Hashing a large file is slow: call from a background coroutine. */
    suspend fun packs(): List<PackView>

    suspend fun download(r: DownloadRequest, progress: (Long, Long) -> Unit): InstallResult
    suspend fun delete(packId: String)

    /** Runs the 40-task evaluation on this phone against the installed model. Null when it cannot run (no model, no runtime, the pack failed its check). */
    suspend fun evaluate(progress: (Int, Int) -> Unit): EvalSummary?

    /** What the model may be used for now (spec 4.15): nothing, helper only, or planner after the gate. */
    suspend fun role(): OfflineRole

    /** The model for a run, cut to its role; null when [role] is [OfflineRole.NONE] or the model could not be opened. */
    fun modelStream(): ModelStream?
}
