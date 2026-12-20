package dev.updraft.core.offline.speech

/**
 * Whisper's log-mel spectrogram (openai/whisper `audio.py` `log_mel_spectrogram`), in Kotlin, for the offline speech pack (docs/NATIVE-APPS-SPEC.md 4.7):
 * 16 kHz audio padded to 30 s, a Hann window of 400 samples with a hop of 160 and reflect padding of 200 on the left (`torch.stft`, centred), the squared
 * magnitude of the first 201 bins, 80 mel filters (the Slaney scale and normalisation of `librosa.filters.mel`, as Whisper's own filter bank), `log10` of at least
 * `1e-10`, a floor of 8 below the maximum, then `(x + 4) / 4`. The result is 80 rows of 3000 frames, the encoder's input.
 *
 * Frames that lie wholly in the padding are exactly zero, so they are not computed: their value is the same constant for every frame and bin. That keeps a 3 s
 * utterance at a few hundred transforms instead of three thousand.
 */
object LogMel {
    const val SAMPLE_RATE = 16_000
    const val N_FFT = 400
    const val HOP = 160
    const val N_MELS = 80
    const val CHUNK_SECONDS = 30
    const val N_SAMPLES = CHUNK_SECONDS * SAMPLE_RATE
    const val N_FRAMES = N_SAMPLES / HOP
    private const val BINS = N_FFT / 2 + 1

    private val window = DoubleArray(N_FFT) { 0.5 - 0.5 * Math.cos(2.0 * Math.PI * it / N_FFT) }
    private val cosTable: Array<DoubleArray> by lazy { Array(BINS) { k -> DoubleArray(N_FFT) { n -> Math.cos(2.0 * Math.PI * k * n / N_FFT) } } }
    private val sinTable: Array<DoubleArray> by lazy { Array(BINS) { k -> DoubleArray(N_FFT) { n -> Math.sin(2.0 * Math.PI * k * n / N_FFT) } } }
    val filters: Array<DoubleArray> by lazy { melFilters() }

    // ----- the Slaney mel scale of librosa -----

    private const val F_SP = 200.0 / 3
    private const val MIN_LOG_HZ = 1000.0
    private const val MIN_LOG_MEL = MIN_LOG_HZ / F_SP
    private val LOG_STEP = Math.log(6.4) / 27.0

    private fun hzToMel(f: Double): Double = if (f >= MIN_LOG_HZ) MIN_LOG_MEL + Math.log(f / MIN_LOG_HZ) / LOG_STEP else f / F_SP
    private fun melToHz(m: Double): Double = if (m >= MIN_LOG_MEL) MIN_LOG_HZ * Math.exp(LOG_STEP * (m - MIN_LOG_MEL)) else F_SP * m

    private fun melFilters(): Array<DoubleArray> {
        val lo = hzToMel(0.0)
        val hi = hzToMel(SAMPLE_RATE / 2.0)
        val melF = DoubleArray(N_MELS + 2) { melToHz(lo + (hi - lo) * it / (N_MELS + 1)) }
        val fft = DoubleArray(BINS) { SAMPLE_RATE / 2.0 * it / (BINS - 1) }
        return Array(N_MELS) { i ->
            val d0 = melF[i + 1] - melF[i]
            val d1 = melF[i + 2] - melF[i + 1]
            val enorm = 2.0 / (melF[i + 2] - melF[i])
            DoubleArray(BINS) { k ->
                val lower = (fft[k] - melF[i]) / d0
                val upper = (melF[i + 2] - fft[k]) / d1
                Math.max(0.0, Math.min(lower, upper)) * enorm
            }
        }
    }

    /** [audio] is mono, 16 kHz, in -1..1. More than 30 s is cut; less is padded with silence. Returns `[80][3000]`. */
    fun compute(audio: FloatArray): Array<FloatArray> {
        val len = Math.min(audio.size, N_SAMPLES)
        val needed = Math.min(N_FRAMES, (len + N_FFT / 2 + HOP - 1) / HOP)
        val logs = Array(N_MELS) { DoubleArray(N_FRAMES) { -10.0 } } // a frame of pure padding: log10(1e-10)
        val re = DoubleArray(BINS)
        val mag = DoubleArray(BINS)
        val frame = DoubleArray(N_FFT)
        for (t in 0 until needed) {
            for (n in 0 until N_FFT) frame[n] = sample(audio, len, t * HOP - N_FFT / 2 + n) * window[n]
            for (k in 0 until BINS) {
                var r = 0.0
                var im = 0.0
                val c = cosTable[k]
                val s = sinTable[k]
                for (n in 0 until N_FFT) { r += frame[n] * c[n]; im -= frame[n] * s[n] }
                re[k] = r
                mag[k] = r * r + im * im
            }
            for (m in 0 until N_MELS) {
                var sum = 0.0
                val f = filters[m]
                for (k in 0 until BINS) sum += f[k] * mag[k]
                logs[m][t] = Math.log10(Math.max(sum, 1e-10))
            }
        }
        var max = -Double.MAX_VALUE
        for (m in 0 until N_MELS) for (t in 0 until N_FRAMES) if (logs[m][t] > max) max = logs[m][t]
        val floor = max - 8.0
        return Array(N_MELS) { m -> FloatArray(N_FRAMES) { t -> ((Math.max(logs[m][t], floor) + 4.0) / 4.0).toFloat() } }
    }

    fun fromPcm16(pcm: ShortArray): Array<FloatArray> = compute(FloatArray(pcm.size) { pcm[it] / 32768f })

    /** The padded signal at [i] with the left reflection `torch.stft` uses; the right side is silence (the audio was padded to 30 s). */
    private fun sample(a: FloatArray, len: Int, i: Int): Double {
        val j = if (i < 0) -i else i
        return if (j < len) a[j].toDouble() else 0.0
    }
}
