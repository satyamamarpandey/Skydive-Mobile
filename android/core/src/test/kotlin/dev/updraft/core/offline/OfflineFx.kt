package dev.updraft.core.offline

import dev.updraft.core.provider.ModelRequest
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

fun tmp(): File = Files.createTempDirectory("updraft-offline").toFile().also { it.deleteOnExit() }

fun sha(bytes: ByteArray): String = Hashes.sha256Hex(bytes)

/** A lock file with one LLM pack of the given files (name, bytes) at https://models.example.com/<name>. */
fun lockFor(vararg files: Pair<String, ByteArray>, id: String = "gemma-test", kind: String = "offline", license: String = "Apache-2.0"): String {
    val fs = files.joinToString(",") { (n, b) -> """{"file":"$n","url":"https://models.example.com/$n","bytes":${b.size},"sha256":"${sha(b)}"}""" }
    return """{"schema":1,"models":{"wakeword":null,"vad":null,"whisper":null,"$kind":{"id":"$id","label":"Test model","license":"$license","licenseNote":"Read it first.","files":[$fs]}}}"""
}

/** Serves bytes by URL. [tamper] changes what a URL returns; [fail] makes a URL fail with an IOException; [announce] sets the announced length. */
class FakeFetcher(private val bodies: MutableMap<String, ByteArray> = HashMap()) : PackFetcher {
    val opened = ArrayList<String>()
    val failing = HashSet<String>()
    var announce: Long? = null
    fun put(file: String, bytes: ByteArray) { bodies["https://models.example.com/$file"] = bytes }
    override fun open(url: String): FetchResponse {
        opened.add(url)
        if (url in failing) throw IOException("down")
        val b = bodies[url] ?: throw IOException("404")
        return FetchResponse(ByteArrayInputStream(b), announce ?: b.size.toLong())
    }
}

/** A model that answers with [answer] for each request, in [chunks] of any size; counts requests. */
class ScriptModel(val chunks: (ModelRequest) -> List<String>) : OnDeviceModel {
    var requests = 0
    var closed = false
    override fun stream(req: ModelRequest): Flow<String> = flow { requests++; for (c in chunks(req)) emit(c) }
    override fun close() { closed = true }
}
