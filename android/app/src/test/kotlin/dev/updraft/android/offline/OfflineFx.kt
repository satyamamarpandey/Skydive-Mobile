package dev.updraft.android.offline

import dev.updraft.android.model.EvalSummary
import dev.updraft.android.model.OfflinePort
import dev.updraft.android.model.PackView
import dev.updraft.core.offline.DownloadRequest
import dev.updraft.core.offline.EvalSuite
import dev.updraft.core.offline.EvalTask
import dev.updraft.core.offline.FetchResponse
import dev.updraft.core.offline.Hashes
import dev.updraft.core.offline.InstallResult
import dev.updraft.core.offline.OfflineRole
import dev.updraft.core.offline.OnDeviceModel
import dev.updraft.core.offline.OnDeviceRuntime
import dev.updraft.core.offline.PackFetcher
import dev.updraft.core.offline.PackFiles
import dev.updraft.core.offline.RecordedEvalScreens
import dev.updraft.core.commands.Verb
import dev.updraft.core.provider.ModelRequest
import dev.updraft.core.provider.ModelStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

val screensDir: File = File(System.getProperty("updraft.repoRoot") ?: "..", "android/screens")

fun sha(b: ByteArray) = Hashes.sha256Hex(b)

fun lock(vararg files: Pair<String, ByteArray>, id: String = "gemma-test"): String {
    val fs = files.joinToString(",") { (n, b) -> """{"file":"$n","url":"https://models.example.com/$n","bytes":${b.size},"sha256":"${sha(b)}"}""" }
    return """{"schema":1,"models":{"wakeword":null,"vad":null,"whisper":null,"offline":{"id":"$id","label":"Test model","license":"Apache-2.0","licenseNote":"Read it first.","files":[$fs]}}}"""
}

class MapFetcher(val bodies: MutableMap<String, ByteArray> = HashMap()) : PackFetcher {
    val opened = ArrayList<String>()
    override fun open(url: String): FetchResponse {
        opened.add(url)
        val b = bodies[url] ?: throw IOException("404")
        return FetchResponse(ByteArrayInputStream(b), b.size.toLong())
    }
}

class MemorySlot(var text: String? = null) : RecordSlot {
    override fun read() = text
    override fun write(text: String) { this.text = text }
    override fun delete() { text = null }
}

class FakeModel(private val answer: (ModelRequest) -> String) : OnDeviceModel {
    var closed = false
    override fun stream(req: ModelRequest): Flow<String> = flow { emit(answer(req)) }
    override fun close() { closed = true }
}

class FakeRuntime(override var available: Boolean = true, var model: (ModelRequest) -> String = { "press home\n" }, var opens: Boolean = true) : OnDeviceRuntime {
    var openCount = 0
    var last: FakeModel? = null
    var openedFiles: PackFiles? = null
    override fun open(files: PackFiles): OnDeviceModel? { openCount++; openedFiles = files; return if (opens) FakeModel(model).also { last = it } else null }
}

val evalText: String get() = File(screensDir, "eval/tasks.json").readText()

fun evalAssets(): EvalAssets = EvalAssets(
    evalText,
    RecordedEvalScreens(File(screensDir, "context.json").readText()) { id -> File(screensDir, "$id.json").takeIf { it.isFile }?.readText() },
)

/** What a perfect model writes for the task the request carries (read from the element table in the request). */
fun perfect(req: ModelRequest): String {
    val tasks = EvalSuite.parse(evalText)!!
    val user = req.messages.last().content
    val t: EvalTask = tasks.first { user.contains("Task: ${it.said}\n") }
    val rows = Regex("""(?m)^#(\d+) \S+ "([^"]*)"""").findAll(user).map { it.groupValues[1] to it.groupValues[2] }.toList()
    val e = t.expect.first()
    val line = when (e.verb) {
        Verb.PRESS -> "press ${e.key}"
        Verb.OPEN -> "open \"${e.target}\""
        Verb.TAP -> "tap #" + rows.first { it.second.contains(e.target!!, ignoreCase = true) }.first
        else -> "type #" + rows.first { it.second.contains(e.target!!, ignoreCase = true) }.first + " \"${e.text}\""
    }
    return "$line\nsay \"ok\"\n"
}

class FakeOfflinePort(override var visible: Boolean = true) : OfflinePort {
    var views: List<PackView> = emptyList()
    var currentRole = OfflineRole.NONE
    val downloads = ArrayList<String>()
    val deletes = ArrayList<String>()
    var evaluations = 0
    var summary: EvalSummary? = EvalSummary(35, 40, true, 1200)
    var result: InstallResult? = null
    var stream: ModelStream? = null
    override suspend fun packs() = views
    override suspend fun download(r: DownloadRequest, progress: (Long, Long) -> Unit): InstallResult { downloads.add(r.packId); progress(5_000_000, 10_000_000); return result ?: InstallResult.Installed(views.first { it.pack.id == r.packId }.pack) }
    override suspend fun delete(packId: String) { deletes.add(packId) }
    override suspend fun evaluate(progress: (Int, Int) -> Unit): EvalSummary? { evaluations++; progress(3, 40); return summary }
    override suspend fun role() = currentRole
    override fun modelStream(): ModelStream? = stream
}
