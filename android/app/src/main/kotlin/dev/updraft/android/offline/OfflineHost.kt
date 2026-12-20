package dev.updraft.android.offline

import dev.updraft.android.model.EvalSummary
import dev.updraft.android.model.OfflinePort
import dev.updraft.android.model.PackView
import dev.updraft.core.offline.DownloadRequest
import dev.updraft.core.offline.EvalHarness
import dev.updraft.core.offline.EvalRecord
import dev.updraft.core.offline.EvalSuite
import dev.updraft.core.offline.InstallResult
import dev.updraft.core.offline.OfflineRole
import dev.updraft.core.offline.OfflineRoles
import dev.updraft.core.offline.OfflineStreams
import dev.updraft.core.offline.OnDeviceModel
import dev.updraft.core.offline.OnDeviceRuntime
import dev.updraft.core.offline.PackFetcher
import dev.updraft.core.offline.PackFiles
import dev.updraft.core.offline.PackInstaller
import dev.updraft.core.offline.PackKind
import dev.updraft.core.offline.PackManifest
import dev.updraft.core.offline.PackStatus
import dev.updraft.core.offline.PackStore
import dev.updraft.core.offline.ScreenSource
import dev.updraft.core.provider.ModelStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The one place the app says which on-device runtimes it holds. */
object OnDeviceRuntimes {
    /**
     * `false`: this build has no LiteRT-LM and no ONNX Runtime. Both are on the list of spec 1.3 and resolve in the build container's Maven mirror, but a
     * runtime without a pinned, licence-reviewed model pack cannot be used or verified here, and each adds tens of megabytes of native code to an APK that
     * could only show a hidden setting. Until the owner pins a pack (`android/app/models.lock.json`) and a runtime is added on purpose here, the on-device
     * setting is absent from the screens whatever the lock file says. `OfflineAppTest` fails the day this flips without the dependency list changing.
     */
    const val AVAILABLE = false

    val NONE: OnDeviceRuntime = object : OnDeviceRuntime {
        override val available: Boolean = false
        override fun open(files: PackFiles): OnDeviceModel? = null
    }
}

/** Where the evaluation record is kept (a small file in app-private storage). */
interface RecordSlot {
    fun read(): String?
    fun write(text: String)
    fun delete()
}

/** The suite and its screens, as the evaluation needs them: the text of `tasks.json` and the recorded screens of `android/screens`. */
class EvalAssets(val tasksJson: String, val screens: ScreenSource)

/**
 * The on-device model of the process (A15): the pinned packs, their download and deletion, the evaluation and the role the model has afterwards. It holds no
 * model until one is asked for, hashes the pack again before opening it, and keeps nothing a screen or a model could use to start a download.
 */
class OfflineHost(
    private val runtime: OnDeviceRuntime,
    lockText: () -> String?,
    private val store: PackStore,
    fetcher: PackFetcher,
    private val record: RecordSlot,
    private val assets: () -> EvalAssets?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val nanos: () -> Long = System::nanoTime,
) : OfflinePort {
    private val manifest = PackManifest.parse(lockText())
    private val installer = PackInstaller({ manifest }, store, fetcher)
    private val llm get() = manifest.ofKind(PackKind.LLM).firstOrNull()

    override val visible: Boolean get() = OfflineRoles.settingVisible(runtime.available, manifest)

    @Volatile private var opened: OnDeviceModel? = null
    @Volatile private var lastRole: OfflineRole = OfflineRole.NONE

    private fun suiteSha(): String = assets()?.let { EvalSuite.sha256(it.tasksJson) } ?: ""

    override suspend fun packs(): List<PackView> = withContext(io) {
        manifest.packs.map { p -> PackView(p, installer.status(p), if (p.kind == PackKind.LLM) EvalRecord.parse(record.read())?.takeIf { it.fingerprint == p.fingerprint } else null) }
    }

    override suspend fun download(r: DownloadRequest, progress: (Long, Long) -> Unit): InstallResult = withContext(io) {
        val res = installer.install(r, progress)
        if (res is InstallResult.Installed && res.pack.kind == PackKind.LLM) { record.delete(); closeModel() } // a new pack has not been evaluated
        res
    }

    override suspend fun delete(packId: String) {
        withContext(io) {
            val p = manifest.find(packId) ?: return@withContext
            installer.delete(p)
            if (p.kind == PackKind.LLM) { record.delete(); closeModel() }
        }
    }

    private fun closeModel() { opened?.let { try { it.close() } catch (_: RuntimeException) { /* gone */ } }; opened = null; lastRole = OfflineRole.NONE }

    override suspend fun role(): OfflineRole = withContext(io) {
        val p = llm
        val r = OfflineRoles.role(runtime.available, if (p == null) PackStatus.NotInstalled else installer.status(p), p, EvalRecord.parse(record.read()), suiteSha())
        lastRole = r
        if (r == OfflineRole.NONE) closeModel()
        r
    }

    /** Verifies the pack again and opens the model, once per process. Null when the runtime has none or the files no longer match their pinned hashes. */
    @Synchronized
    private fun model(): OnDeviceModel? {
        opened?.let { return it }
        val p = llm ?: return null
        if (!runtime.available || installer.status(p) != PackStatus.Verified) return null
        val files = PackFiles(p, p.files.associate { it.file to store.fileFor(p.id, it.file) })
        return runtime.open(files)?.also { opened = it }
    }

    override suspend fun evaluate(progress: (Int, Int) -> Unit): EvalSummary? = withContext(io) {
        val p = llm ?: return@withContext null
        val a = assets() ?: return@withContext null
        val tasks = EvalSuite.parse(a.tasksJson) ?: return@withContext null
        val m = model() ?: return@withContext null
        val report = EvalHarness(a.screens, nanos).run(m, tasks, suiteSha(), progress)
        record.write(EvalRecord.of(p, report, clock()).toJson())
        EvalSummary(report.passed, report.total, report.gatePassed, report.slowestMs)
    }

    /** Only what the last [role] said: a helper is cut to one command line, a planner is given the model whole. */
    override fun modelStream(): ModelStream? {
        val role = lastRole
        if (role == OfflineRole.NONE) return null
        val m = opened ?: return null
        return OfflineStreams.forRole(role, m)
    }

    /** Looks at the pack and the record again and opens the model, so that [modelStream] has something to give. Called when a run is about to start. */
    suspend fun prepare(): OfflineRole {
        val r = role()
        if (r != OfflineRole.NONE) withContext(io) { model() }
        return r
    }
}
