package dev.updraft.core.offline.speech

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** GPT-2's byte-level BPE vocabulary (the file `vocab.json` of a Whisper pack): token strings to ids, and back to the bytes they stand for. */
class ByteLevelVocab(private val idToToken: Map<Int, String>) {
    /** The text of [ids]: bytes are put together first, so a character split over two tokens is decoded whole. Ids that are not in the vocabulary are skipped. */
    fun decode(ids: List<Int>): String {
        val bytes = java.io.ByteArrayOutputStream()
        for (id in ids) {
            val tok = idToToken[id] ?: continue
            for (ch in tok) bytes.write(CHAR_TO_BYTE[ch] ?: continue)
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    companion object {
        /** GPT-2 `bytes_to_unicode`, inverted: printable bytes stand for themselves, the other 68 are shifted to 256 and up. */
        private val CHAR_TO_BYTE: Map<Char, Int> by lazy {
            val bs = ArrayList<Int>()
            bs.addAll(33..126); bs.addAll(161..172); bs.addAll(174..255)
            val out = HashMap<Char, Int>()
            for (b in bs) out[b.toChar()] = b
            var n = 0
            for (b in 0..255) if (b !in bs) { out[(256 + n).toChar()] = b; n++ }
            out
        }

        fun parse(vocabJson: String): ByteLevelVocab? {
            val o = try { Json.parseToJsonElement(vocabJson) as? JsonObject } catch (_: Exception) { null } ?: return null
            val m = HashMap<Int, String>(o.size * 2)
            for ((k, v) in o) m[(v as? JsonPrimitive)?.intOrNull ?: return null] = k
            return ByteLevelVocab(m)
        }
    }
}

/**
 * The special tokens of a Whisper vocabulary, looked up by their names in the pack's own tokenizer file rather than assumed: the ids differ between the
 * English-only and the multilingual models.
 */
class WhisperTokens(
    val sot: Int, val eot: Int, val transcribe: Int, val noTimestamps: Int, val languages: Map<String, Int>, val timestampBegin: Int, val suppress: Set<Int>,
    /** The id of the space token, which may not begin a transcript (Whisper's `suppress_blank`), or -1. */
    val space: Int = -1,
) {
    companion object {
        /** [named] is the `added_tokens` of the tokenizer: `<|startoftranscript|>`, `<|en|>`, ... to ids. Null when a token a transcript needs is missing. */
        fun fromNames(named: Map<String, Int>, suppress: Set<Int> = emptySet(), space: Int = -1): WhisperTokens? {
            val sot = named["<|startoftranscript|>"] ?: return null
            val eot = named["<|endoftext|>"] ?: return null
            val transcribe = named["<|transcribe|>"] ?: return null
            val nots = named["<|notimestamps|>"] ?: return null
            val langs = named.filterKeys { it.length in 5..8 && it.startsWith("<|") && it.endsWith("|>") && it.substring(2, it.length - 2).let { c -> c.length in 2..3 && c.all { ch -> ch in 'a'..'z' } } }
                .mapKeys { it.key.substring(2, it.key.length - 2) }
                .filterKeys { it !in setOf("nospeech") }
            return WhisperTokens(sot, eot, transcribe, nots, langs, nots + 1, suppress, space)
        }
    }
}

/** The two halves of the Whisper network as the decoder uses them. The ONNX implementation (encoder and decoder sessions) is the runtime's, not this build's. */
interface WhisperNetwork {
    /** Runs the encoder on [mel] (`[80][3000]`) and keeps what the decoder needs. */
    fun encode(mel: Array<FloatArray>)

    /** The decoder's logits for the next token after [tokens] (the whole sequence so far), one value per vocabulary id. */
    fun logits(tokens: IntArray): FloatArray
}

/**
 * Greedy decoding, no timestamps, as `whisper.decode` does at temperature 0: the prompt is `<|startoftranscript|>`, the language, `<|transcribe|>` and
 * `<|notimestamps|>`; at each step the suppressed tokens (and every timestamp token) are masked, a blank may not come first, and the largest logit wins until
 * `<|endoftext|>` or [maxTokens]. A token that repeats [maxRepeat] times in a row ends the transcript: without Whisper's temperature fallback a loop is
 * the one failure of greedy decoding, and an unfinished loop would block the recogniser.
 */
class WhisperDecoder(private val tokens: WhisperTokens, private val vocab: ByteLevelVocab, private val maxTokens: Int = 224, private val maxRepeat: Int = 12) {
    /** The language Whisper thinks it hears: the largest logit at `<|startoftranscript|>` among the language tokens. Null when the pack has none. */
    fun detectLanguage(net: WhisperNetwork): String? {
        if (tokens.languages.isEmpty()) return null
        val l = net.logits(intArrayOf(tokens.sot))
        return tokens.languages.entries.filter { it.value < l.size }.maxByOrNull { l[it.value] }?.key
    }

    fun decode(net: WhisperNetwork, language: String?): String {
        val lang = (language ?: detectLanguage(net))?.let { tokens.languages[it] }
        val seq = ArrayList<Int>()
        seq.add(tokens.sot)
        if (lang != null) seq.add(lang)
        seq.add(tokens.transcribe)
        seq.add(tokens.noTimestamps)
        val prompt = seq.size
        var repeat = 0
        for (step in 0 until maxTokens) {
            val l = net.logits(seq.toIntArray())
            for (id in tokens.suppress) if (id in l.indices) l[id] = Float.NEGATIVE_INFINITY
            for (id in tokens.timestampBegin until l.size) l[id] = Float.NEGATIVE_INFINITY
            if (step == 0) {
                if (tokens.eot in l.indices) l[tokens.eot] = Float.NEGATIVE_INFINITY
                if (tokens.space in l.indices) l[tokens.space] = Float.NEGATIVE_INFINITY
            }
            var best = 0
            for (i in l.indices) if (l[i] > l[best]) best = i
            if (best == tokens.eot) break
            repeat = if (seq.size > prompt && seq.last() == best) repeat + 1 else 0
            seq.add(best)
            if (repeat >= maxRepeat) break
        }
        return vocab.decode(seq.drop(prompt)).trim()
    }
}
