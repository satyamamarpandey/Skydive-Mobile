package dev.updraft.core.workflow

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Reads the text of a file the person chose to import (4.11): at most [WorkflowLimits.MAX_FILE_BYTES] bytes, well-formed UTF-8, nothing else. The
 * caller gets text and nothing more: no name, no path, no type. It reads one more byte than the limit so that "too big" is known without reading
 * the rest of a huge file into memory.
 */
object WorkflowFileText {
    fun read(input: InputStream): WorkflowResult<String> {
        val limit = WorkflowLimits.MAX_FILE_BYTES
        val buf = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(8 * 1024)
        while (buf.size() <= limit) {
            val n = try { input.read(chunk, 0, minOf(chunk.size, limit + 1 - buf.size())) } catch (_: java.io.IOException) { return fail(WorkflowError.NotJson) }
            if (n < 0) break
            buf.write(chunk, 0, n)
        }
        if (buf.size() > limit) return fail(WorkflowError.TooBig)
        return try {
            ok(Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(buf.toByteArray())).toString())
        } catch (_: CharacterCodingException) {
            fail(WorkflowError.NotJson)
        }
    }
}
