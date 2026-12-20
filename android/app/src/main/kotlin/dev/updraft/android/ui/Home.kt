package dev.updraft.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.updraft.android.model.AppController
import dev.updraft.android.model.Dest
import dev.updraft.core.agent.Utterance
import dev.updraft.core.provider.Catalog
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(c: AppController) {
    val scope = rememberCoroutineScope()
    ScreenFrame(c, c.t("n.home.title")) {
        for (id in c.settings.notices) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    USubheading(c.t("notice.title"))
                    UBody(c.t(if (id == "vault-unavailable") "n.notice.vaultUnavailable" else "n.notice.keysRemembered"))
                    UButton(c.t("notice.ok"), onClick = { c.dismissNotice(id) }, kind = ButtonKind.TONAL)
                }
            }
        }
        c.blocked?.let { BlockedCard(c, it.message) }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                USubheading(c.t(if (c.accessibilityOn) "n.home.controlOn" else "n.home.controlOff"))
                UBody(c.t(if (c.accessibilityOn) "n.home.controlOnBody" else "n.home.controlOffBody"))
                if (!c.accessibilityOn) UButton(c.t("n.home.turnOn"), onClick = { c.requestControl() }, modifier = Modifier.fillMaxWidth())
            }
        }
        if (c.restrictedHelp) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    USubheading(c.t("n.restricted.title"))
                    UBody(c.t("n.restricted.body"))
                    UBody(c.t("n.restricted.steps"))
                    UButton(c.t("n.restricted.openInfo"), onClick = { c.openAppInfo() }, modifier = Modifier.fillMaxWidth())
                    UButton(c.t("n.restricted.dismiss"), onClick = { c.dismissRestrictedHelp() }, kind = ButtonKind.TEXT)
                }
            }
        }
        if (c.keysLocked) {
            UButton(c.t("n.keys.unlock"), onClick = { scope.launch { c.unlockKeys() } }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        }
        val provider = Catalog.spec(c.settings.provider).label
        UBody(c.t("n.home.provider", "provider" to provider))
        UBody(c.t("n.home.mode", "mode" to c.t("ui.mode.${c.settings.mode.id}")))
        UBody(c.t("n.home.apps", "count" to c.policy.enabledIds(c.permissions).size))
        if (c.accessibilityOn) AskBox(c)
        if (c.answer.isNotEmpty()) AnswerView(c, c.answer)
        UButton(c.t("ui.appsAria"), onClick = { c.navigate(Dest.Apps()) }, modifier = Modifier.fillMaxWidth())
        UButton(c.t("n.home.activity"), onClick = { c.navigate(Dest.Activity) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        UButton(c.t("settings.title"), onClick = { c.navigate(Dest.Settings) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
    }
}

/**
 * The ask box (A10, A14): typed words and the microphone are the two ways a person starts a run. Send turns the text into the person's own
 * words; the microphone listens for one utterance and shows what it hears here as it goes.
 */
@Composable
fun AskBox(c: AppController) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            UTextField(c.t("n.ask.label"), c.askText, c::editAsk, hint = if (c.listening) c.t("n.ask.listening") else c.t("n.ask.hint"))
            UButton(c.t("n.ask.send"), onClick = { c.submitAsk(Utterance.typed(c.askText.trim())) }, modifier = Modifier.fillMaxWidth(), enabled = c.askText.isNotBlank() && !c.running)
            if (c.voiceAvailable) UButton(c.t(if (c.listening) "n.ask.micStop" else "n.ask.mic"), onClick = { c.toggleMic() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        }
    }
}

/** The Blocked card (docs/ARCHITECTURE.md 6.4, D5, D6): what was refused and one button that opens the panel. It never grants. */
@Composable
fun BlockedCard(c: AppController, message: String) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            USubheading(c.t("ui.blocked.title"))
            UBody(message)
            UButton(c.t("ui.blocked.open"), onClick = { c.openBlocked() })
        }
    }
}
