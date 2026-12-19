package dev.updraft.core.provider

/**
 * Server-sent events, one line at a time. Feed each line without its terminator; a blank line ends an event and returns its
 * `data:` payload (several data lines joined by a line feed), or null when the event carried none. [finish] flushes what is left
 * when the stream ended without a blank line (js/providers.js `readSSE`).
 */
class SseParser {
    private val data = ArrayList<String>()

    fun feedLine(line: String): String? {
        if (line.isEmpty()) return flush()
        if (line.startsWith("data:")) {
            val v = line.substring(5)
            data.add(if (v.startsWith(" ")) v.substring(1) else v)
        }
        return null
    }

    private fun flush(): String? {
        if (data.isEmpty()) return null
        val s = data.joinToString("\n")
        data.clear()
        return s.ifEmpty { null }
    }

    fun finish(): String? {
        if (data.isEmpty()) return null
        val s = data.joinToString("\n") { it.trim() }
        data.clear()
        return s.ifEmpty { null }
    }

    companion object {
        /** All payloads of a complete body held in memory (tests, and bodies that are not streamed). */
        fun parse(body: String): List<String> {
            val p = SseParser()
            val out = ArrayList<String>()
            for (line in body.split("\r\n", "\n")) p.feedLine(line)?.let { out.add(it) }
            p.finish()?.let { out.add(it) }
            return out
        }
    }
}
