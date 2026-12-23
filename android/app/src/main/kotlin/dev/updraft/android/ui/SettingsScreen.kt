package dev.updraft.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.updraft.android.model.AppController
import dev.updraft.android.model.Dest
import dev.updraft.core.provider.Catalog
import dev.updraft.core.settings.AskLevel
import dev.updraft.core.settings.THEMES
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(c: AppController) {
    val scope = rememberCoroutineScope()
    val s = c.settings
    val on = c.t("apps.on")
    val off = c.t("apps.off")
    ScreenFrame(c, c.t("settings.title"), leading = { BackButton(c) }) {
        // The account screens exist only in a build with a configuration (AC4): no entry, no string, nothing, without one.
        if (c.account != null) {
            USubheading(c.t("account.title"))
            UButton(c.t("account.title"), onClick = { c.navigate(Dest.Account) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        }

        USubheading(c.t("settings.provider"))
        UBody(c.t("n.home.provider", "provider" to Catalog.spec(s.provider).label))
        UButton(c.t("n.settings.providerBtn"), onClick = { c.navigate(Dest.Provider) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)

        USubheading(c.t("ui.mode.label"))
        for (m in c.availableModes) {
            UChoice(c.t("ui.mode.${m.id}"), s.mode == m, { c.setMode(m) }, detail = c.t("n.mode.${m.id}.title"))
        }

        USubheading(c.t("n.settings.askLevel"))
        UChoice(c.t("n.ask.every"), s.askLevel == AskLevel.EVERY_ACTION, { c.setAskLevel(AskLevel.EVERY_ACTION) }, detail = c.t("n.ask.every.detail"))
        UChoice(c.t("n.ask.matters"), s.askLevel == AskLevel.WHEN_IT_MATTERS, { c.setAskLevel(AskLevel.WHEN_IT_MATTERS) }, detail = c.t("n.ask.matters.detail"))
        UBody(c.t("n.ask.sensitiveNote"))

        USubheading(c.t("n.handsFree.title"))
        UBody(c.t("n.handsFree.detail"))
        if (c.handsFreeMinutes > 0) {
            UBody(c.t("n.handsFree.on", "minutes" to c.handsFreeMinutes))
            UButton(c.t("n.handsFree.end"), onClick = { c.endHandsFree() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        } else {
            UBody(c.t("n.handsFree.off"))
            for ((minutes, key) in listOf(15 to "n.handsFree.d15", 60 to "n.handsFree.d60", 240 to "n.handsFree.d240", 480 to "n.handsFree.d480")) {
                UButton(c.t("n.handsFree.start", "duration" to c.t(key)), onClick = { scope.launch { c.startHandsFree(minutes) } }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
            }
        }

        USubheading(c.t("settings.uiLang"))
        UButton(c.t("n.settings.languageBtn"), onClick = { c.navigate(Dest.Language) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)

        USubheading(c.t("settings.theme"))
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (th in THEMES) UChoice(c.t("settings.theme.$th"), s.theme == th, { c.setTheme(th) })
        }

        USubheading(c.t("n.settings.voice"))
        // 7.1: listening and the wake word start a task, so they are behind the wall too; Stop and every switch that only closes something are not.
        if (c.voiceAvailable && !c.walled) USwitchRow(c.t("n.settings.voiceReady"), c.voiceReady, { c.switchVoiceReady(it) }, on, off, detail = c.t("n.settings.voiceReady.detail"))
        if (c.wakeAvailable && !c.walled) {
            USwitchRow(c.t("n.settings.wakeWord", "phrase" to c.wakePhrase), s.wakeWord, { c.setWakeWord(it) }, on, off, detail = c.t("n.settings.wakeWord.detail"))
            USwitchRow(c.t("n.settings.wakeScreenOff"), s.wakeScreenOff, { c.setWakeScreenOff(it) }, on, off, detail = c.t("n.settings.wakeScreenOff.detail"))
        }
        if (c.liveAvailable && !c.walled) UButton(c.t("n.live.settingsBtn"), onClick = { c.navigate(Dest.Realtime) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        USwitchRow(c.t("settings.speak"), s.speakReplies, { c.setSpeakReplies(it) }, on, off)
        USwitchRow(c.t("n.settings.networkRecognizer"), s.networkRecognizer, { c.setNetworkRecognizer(it) }, on, off, detail = c.t("n.settings.networkRecognizer.detail"))
        USwitchRow(c.t("n.settings.stream"), s.streamVoice, { c.setStreamVoice(it) }, on, off, detail = c.t("n.settings.stream.detail"))
        if (s.streamVoice) {
            USwitchRow(c.t("n.settings.earlyOpen"), s.earlyOpen, { c.setEarlyOpen(it) }, on, off, detail = c.t("n.settings.earlyOpen.detail"))
            USwitchRow(c.t("n.settings.streamTone"), s.streamTone, { c.setStreamTone(it) }, on, off, detail = c.t("n.settings.streamTone.detail"))
        }

        if (c.offlineVisible) OfflineSection(c)

        USubheading(c.t("n.settings.screen"))
        USwitchRow(c.t("n.settings.screenToModel"), s.screenToModel, { c.setScreenToModel(it) }, on, off, detail = c.t("n.settings.screenToModel.detail"))

        USubheading(c.t("n.settings.more"))
        UButton(c.t("settings.appsBtn"), onClick = { c.navigate(Dest.Apps()) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        UButton(c.t("n.home.activity"), onClick = { c.navigate(Dest.Activity) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        UButton(c.t("settings.diag.title"), onClick = { c.navigate(Dest.Diagnostics) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        UButton(c.t("n.settings.disclosureAgain"), onClick = { c.navigate(Dest.Disclosure) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        UButton(c.t("settings.forget"), onClick = { scope.launch { c.forgetKeys() } }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        UBody(c.t("settings.build", "version" to dev.updraft.android.BuildConfig.VERSION_NAME, "build" to dev.updraft.android.BuildConfig.FLAVOR))
        UBody(c.t("n.settings.openSource"))
    }
}
