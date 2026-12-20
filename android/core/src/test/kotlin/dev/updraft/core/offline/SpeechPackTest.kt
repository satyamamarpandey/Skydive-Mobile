package dev.updraft.core.offline

import dev.updraft.core.offline.speech.ByteLevelVocab
import dev.updraft.core.offline.speech.EndPointConfig
import dev.updraft.core.offline.speech.EndPointer
import dev.updraft.core.offline.speech.LogMel
import dev.updraft.core.offline.speech.Rechunker
import dev.updraft.core.offline.speech.VadEvent
import dev.updraft.core.offline.speech.VadModel
import dev.updraft.core.offline.speech.WhisperDecoder
import dev.updraft.core.offline.speech.WhisperNetwork
import dev.updraft.core.offline.speech.WhisperPack
import dev.updraft.core.offline.speech.WhisperTokens
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The offline speech pack as far as it runs without a runtime: Whisper's log-mel against a fixture, greedy decoding over a scripted network, byte-level
 * detokenising, and Silero-style end-pointing over scripted probabilities.
 */
class SpeechPackTest {
    // ---------- log-mel ----------

    private val fixture: JsonObject = Json.parseToJsonElement(File(SpeechPackTest::class.java.getResource("/offline/whisper-mel.json")!!.toURI()).readText()).jsonObject
    private fun signal(n: Int): FloatArray = FloatArray(n) { i ->
        (0.5 * Math.sin(2 * Math.PI * 440.0 * i / 16000) + 0.25 * Math.sin(2 * Math.PI * 1234.5 * i / 16000) + 0.1 * Math.sin(2 * Math.PI * 3000.0 * i / 16000 * (1 + i / (2.0 * n)))).toFloat()
    }

    @Test fun theLogMelMatchesTheNumpyTranscriptionOfWhispersAudioPy() {
        val got = LogMel.compute(signal(fixture["samples"]!!.jsonPrimitive.content.toInt()))
        assertEquals(80, got.size)
        assertEquals(3000, got[0].size)
        val want = fixture["mel"]!!.jsonArray
        var worst = 0.0
        for (m in 0 until 80) for (t in 0 until 24) worst = Math.max(worst, Math.abs(got[m][t] - want[m].jsonArray[t].jsonPrimitive.doubleOrNull!!))
        assertTrue("largest difference $worst", worst < 2e-3) // float32 audio against float64 reference
    }

    @Test fun everyFrameOfPaddingHasTheSameValue() {
        val got = LogMel.compute(signal(3200))
        val tail = fixture["tailValue"]!!.jsonPrimitive.doubleOrNull!!
        for (m in intArrayOf(0, 40, 79)) for (t in intArrayOf(100, 1500, 2999)) assertEquals(tail, got[m][t].toDouble(), 2e-3)
    }

    @Test fun theMelFilterBankMatchesLibrosaSlaneyForSomeRows() {
        val rows = fixture["filterRows"]!!.jsonObject
        for ((k, v) in rows) {
            val want = (v as JsonArray).map { (it as JsonPrimitive).doubleOrNull!! }
            val got = LogMel.filters[k.toInt()]
            assertEquals(want.size, got.size)
            for (i in want.indices) assertEquals("row $k bin $i", want[i], got[i], 1e-6)
        }
    }

    @Test fun silenceIsOneConstantAndAudioLongerThanThirtySecondsIsCut() {
        val s = LogMel.compute(FloatArray(0))
        assertEquals(s[0][0], s[79][2999], 0f)
        assertEquals(-1.5f, s[10][10], 1e-6f) // (-10 + 4) / 4 for a spectrogram whose maximum is the floor itself
        val long = LogMel.compute(FloatArray(LogMel.N_SAMPLES + 5000) { 0.1f })
        assertEquals(3000, long[0].size)
    }

    @Test fun pcm16IsScaledToMinusOneToOne() {
        val a = LogMel.fromPcm16(ShortArray(1600) { (it * 20).toShort() })
        val b = LogMel.compute(FloatArray(1600) { (it * 20).toShort() / 32768f })
        assertEquals(a[5][3], b[5][3], 0f)
    }

    // ---------- the vocabulary and the decoder ----------

    // GPT-2 byte-level: "Ġ" is the space byte (0x20 shifted to U+0120); "Ã©" are the two bytes of "é".
    private val vocab = ByteLevelVocab.parse("""{"hello":1,"Ġworld":2,"Ã":3,"©":4,"Ġ":5,"!":6}""")!!

    @Test fun byteLevelTokensBecomeTextAndASplitCharacterIsDecodedWhole() {
        assertEquals("hello world!", vocab.decode(listOf(1, 2, 6)))
        assertEquals("é", vocab.decode(listOf(3, 4)))
        assertEquals("a token that is not in the vocabulary is skipped", "hello", vocab.decode(listOf(1, 999)))
        assertNull(ByteLevelVocab.parse("""{"a":"x"}"""))
        assertNull(ByteLevelVocab.parse("not json"))
    }

    private val named = mapOf(
        "<|endoftext|>" to 50, "<|startoftranscript|>" to 51, "<|en|>" to 52, "<|de|>" to 53, "<|transcribe|>" to 54, "<|notimestamps|>" to 55, "<|nospeech|>" to 56, "<|0.00|>" to 57,
    )

    @Test fun theSpecialTokensAreFoundByNameAndAMissingOneRefusesThePack() {
        val t = WhisperTokens.fromNames(named)!!
        assertEquals(51, t.sot); assertEquals(50, t.eot); assertEquals(54, t.transcribe); assertEquals(55, t.noTimestamps); assertEquals(56, t.timestampBegin)
        assertEquals(setOf("en", "de"), t.languages.keys)
        assertNull(WhisperTokens.fromNames(named - "<|endoftext|>"))
        assertNull(WhisperTokens.fromNames(named - "<|notimestamps|>"))
    }

    /** A network that answers each step with the next scripted best token, and records what it was asked. */
    private class Net(val script: List<Int>, val vocabSize: Int = 60, val extra: (Int, FloatArray) -> Unit = { _, _ -> }) : WhisperNetwork {
        var encoded = 0
        val asked = ArrayList<List<Int>>()
        override fun encode(mel: Array<FloatArray>) { encoded++ }
        override fun logits(tokens: IntArray): FloatArray {
            asked.add(tokens.toList())
            val l = FloatArray(vocabSize)
            val i = asked.size - 1
            l[script[Math.min(i, script.size - 1)]] = 5f
            extra(i, l)
            return l
        }
    }

    private val tokens = WhisperTokens.fromNames(named, suppress = setOf(9), space = 5)!!
    private val decoder = WhisperDecoder(tokens, vocab)

    @Test fun greedyDecodingWritesTheTokensUntilEndOfText() {
        val net = Net(listOf(1, 2, 6, 50))
        assertEquals("hello world!", decoder.decode(net, "en"))
        assertEquals(listOf(51, 52, 54, 55), net.asked[0])
        assertEquals(listOf(51, 52, 54, 55, 1, 2), net.asked[2])
    }

    @Test fun theLanguageIsDetectedFromTheStartTokenWhenNoneIsGiven() {
        val net = Net(listOf(53, 1, 50)) // the first answer (at <|startoftranscript|>) is "de"
        assertEquals("de", decoder.detectLanguage(Net(listOf(53))))
        assertEquals("hello", decoder.decode(net, null))
        assertEquals(53, net.asked[1][1])
    }

    @Test fun aBlankMayNotComeFirst() {
        // At step 0 the largest logits are end-of-text and the space token; both are masked, so the next best ("hello") is written.
        val net = Net(listOf(50, 50), extra = { i, l -> if (i == 0) { l[5] = 4.9f; l[1] = 1f } })
        assertEquals("hello", decoder.decode(net, "en"))
        assertEquals(2, net.asked.size)
    }

    @Test fun aTimestampTokenIsNeverChosen() {
        val net = Net(listOf(50, 50), extra = { i, l -> if (i == 0) { l[58] = 9f; l[1] = 1f } })
        assertEquals("hello", decoder.decode(net, "en"))
    }

    @Test fun aSuppressedTokenIsNeverChosen() {
        val net = Net(listOf(50, 50), extra = { i, l -> if (i == 0) { l[9] = 9f; l[2] = 1f } })
        assertEquals("world", decoder.decode(net, "en"))
    }

    @Test fun aLoopEndsTheTranscriptInsteadOfRunningToTheLimit() {
        val net = Net(listOf(1))
        val out = WhisperDecoder(tokens, vocab, maxTokens = 224, maxRepeat = 5).decode(net, "en")
        assertTrue(net.asked.size <= 10)
        assertTrue(out.startsWith("hello"))
    }

    @Test fun theTokenLimitEndsADecodeThatNeverReachesEndOfText() {
        val net = Net(listOf(1, 2))
        WhisperDecoder(tokens, vocab, maxTokens = 7, maxRepeat = 100).decode(net, "en")
        assertEquals(7, net.asked.size)
    }

    // ---------- end-pointing ----------

    private fun feed(p: EndPointer, prob: Float, frames: Int): List<VadEvent> = (0 until frames).mapNotNull { p.accept(prob) }

    @Test fun speechStartsAfterTheMinimumAndEndsAfterTheSilence() {
        val p = EndPointer(EndPointConfig())
        assertTrue(feed(p, 0.1f, 20).isEmpty())
        val start = feed(p, 0.9f, 8) // 8 x 32 ms = 256 ms >= 250 ms
        assertTrue(start.single() is VadEvent.Started)
        assertTrue(p.inSpeech)
        assertTrue(feed(p, 0.9f, 30).isEmpty())
        assertTrue("a short pause does not end it", feed(p, 0.1f, 10).isEmpty())
        val end = feed(p, 0.1f, 20).single() as VadEvent.Ended
        assertEquals(false, end.forced)
        assertTrue(!p.inSpeech)
    }

    @Test fun aBlipShorterThanTheMinimumIsNotSpeech() {
        val p = EndPointer()
        assertTrue(feed(p, 0.9f, 4).isEmpty())
        assertTrue(feed(p, 0.1f, 4).isEmpty())
        assertTrue(feed(p, 0.9f, 4).isEmpty())
        assertTrue(!p.inSpeech)
    }

    @Test fun aDipBetweenTheTwoThresholdsDoesNotCountAsSilence() {
        val p = EndPointer()
        feed(p, 0.9f, 10)
        assertTrue(feed(p, 0.42f, 60).isEmpty()) // above the lower threshold: still speaking
        assertTrue(p.inSpeech)
    }

    @Test fun anUtteranceIsCutAtTheLongestThatWhisperTakes() {
        val p = EndPointer(EndPointConfig(maxSpeechMs = 2_000))
        val ev = feed(p, 0.9f, 100)
        assertTrue(ev.first() is VadEvent.Started)
        assertEquals(true, (ev[1] as VadEvent.Ended).forced)
    }

    @Test fun theRechunkerCutsEightyMillisecondFramesIntoVadFramesAndKeepsTheRest() {
        val r = Rechunker()
        val a = r.feed(ShortArray(1280)) // two chunks of 512, 256 left
        assertEquals(2, a.size)
        assertEquals(512, a[0].size)
        assertEquals(3, r.feed(ShortArray(1280)).size) // 256 left + 1280 = 1536 = 3 x 512
        r.reset()
        assertEquals(0, r.feed(ShortArray(100)).size)
    }

    @Test fun anUtteranceHeardIsDecodedOnceAndKeptNowhere() {
        var heard = 0
        val vad = object : VadModel {
            override fun probability(frame: ShortArray): Float = if (frame[0].toInt() != 0) 0.9f else 0.05f
            override fun reset() { heard++ }
        }
        val net = Net(listOf(1, 2, 6, 50))
        val pack = WhisperPack(vad, net, WhisperDecoder(tokens, vocab))
        var out: String? = null
        val silence = ShortArray(1280)
        val voice = ShortArray(1280) { 1000 }
        repeat(10) { assertNull(pack.accept(silence, "en")) }
        repeat(15) { assertNull(pack.accept(voice, "en")) }
        for (i in 0 until 20) pack.accept(silence, "en")?.let { out = it }
        assertEquals("hello world!", out)
        assertEquals(1, net.encoded)
        assertTrue("the VAD was reset when the utterance was handed over", heard >= 1)
        repeat(30) { assertNull("nothing more is decoded from silence", pack.accept(silence, "en")) }
        assertEquals(1, net.encoded)
    }

    @Test fun cancelDropsWhatWasHeardWithoutDecoding() {
        val vad = object : VadModel { override fun probability(frame: ShortArray) = 0.9f; override fun reset() = Unit }
        val net = Net(listOf(50))
        val pack = WhisperPack(vad, net, WhisperDecoder(tokens, vocab))
        repeat(20) { pack.accept(ShortArray(1280) { 5 }, "en") }
        pack.cancel()
        assertEquals(0, net.encoded)
    }
}
