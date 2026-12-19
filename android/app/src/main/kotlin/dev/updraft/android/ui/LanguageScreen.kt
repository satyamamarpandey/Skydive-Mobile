package dev.updraft.android.ui

import androidx.compose.runtime.Composable
import dev.updraft.android.model.AppController
import dev.updraft.core.i18n.Catalogs
import dev.updraft.core.i18n.NativeStrings
import dev.updraft.core.voice.SPEECH_LANGS

/** The name of each language in that language, so a person can find theirs whatever language is on. */
val LANGUAGE_NAMES: Map<String, String> = mapOf(
    "en" to "English", "es" to "Español", "hi" to "हिन्दी", "pt-BR" to "Português (Brasil)", "id" to "Bahasa Indonesia", "ar" to "العربية",
    "fr" to "Français", "bn" to "বাংলা", "ru" to "Русский", "ja" to "日本語", "zh-Hans" to "简体中文", "de" to "Deutsch", "tr" to "Türkçe", "ur" to "اردو",
)

@Composable
fun LanguageScreen(c: AppController) {
    ScreenFrame(c, c.t("settings.uiLang"), leading = { BackButton(c) }) {
        UChoice(c.t("settings.auto"), c.settings.uiLocale.isEmpty(), { c.setUiLocale("") })
        for (tag in Catalogs.SUPPORTED) {
            val name = LANGUAGE_NAMES.getValue(tag)
            val label = if (NativeStrings.reviewed(tag)) name else c.t("settings.beta", "name" to name)
            UChoice(label, c.settings.uiLocale == tag, { c.setUiLocale(tag) })
        }
        USubheading(c.t("settings.speechLang"))
        UChoice(c.t("settings.speechAuto"), c.settings.speechLang.isEmpty(), { c.setSpeechLang("") })
        for (tag in SPEECH_LANGS) UChoice(tag, c.settings.speechLang == tag, { c.setSpeechLang(tag) })
        UBody(c.t("n.language.note"))
    }
}
