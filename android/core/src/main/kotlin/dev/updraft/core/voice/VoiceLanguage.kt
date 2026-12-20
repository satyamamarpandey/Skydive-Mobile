package dev.updraft.core.voice

import java.util.Locale

/** The language choices of voice (spec 4.7): one recognition tag, and the grammars to try, from the setting, the app language and the device. */
object VoiceLanguage {
    /** The recognition and speech tag: the person's choice, else the default of the app language, else the device's. */
    fun tag(speechLang: String?, uiLocale: String?, deviceTags: List<String>): String = speechTag(speechLang, uiLocale, deviceTags.firstOrNull() ?: "")

    /** Grammar languages, most specific first, no repeats: the tag, the app language, the device languages. English is added by the matchers. */
    fun grammarLangs(speechLang: String?, uiLocale: String?, deviceTags: List<String>): List<String> {
        val out = ArrayList<String>()
        for (t in listOf(tag(speechLang, uiLocale, deviceTags), uiLocale ?: "") + deviceTags) if (t.isNotEmpty() && t !in out) out.add(t)
        return out
    }

    fun settings(speechLang: String?, uiLocale: String?, deviceTags: List<String>, networkOn: Boolean, stableMs: Int): VoiceSettings =
        VoiceSettings(tag(speechLang, uiLocale, deviceTags), grammarLangs(speechLang, uiLocale, deviceTags), networkOn, stableMs.coerceIn(STABLE_MIN_MS, STABLE_MAX_MS))

    fun locale(tag: String): Locale = Locale.forLanguageTag(tag)
}
