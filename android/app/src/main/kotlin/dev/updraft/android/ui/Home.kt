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
import dev.updraft.core.capture.CaptureKind
import dev.updraft.core.capture.RecordPhase
import dev.updraft.core.capture.RecordRequest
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
                // The switch was turned on in the phone's settings without the notice being agreed to: nothing can act, and this is the way to the notice.
                if (c.accessibilityOn && !c.hasDisclosureConsent) {
                    UBody(c.t("n.home.needsAgreement"))
                    UButton(c.t("n.home.readNotice"), onClick = { c.requestControl() }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        if (c.serviceDown) {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    USubheading(c.t("n.serviceDown.title"))
                    UBody(c.t("n.run.serviceDown"))
                    UButton(c.t("n.serviceDown.open"), onClick = { c.requestControl() }, modifier = Modifier.fillMaxWidth())
                }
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
        UBody(c.t("n.home.mode", "mode" to c.modeLabel(c.settings.mode)))
        UBody(c.t("n.home.apps", "count" to c.policy.enabledIds(c.permissions).size))
        if (c.policy.enabledIds(c.permissions).isEmpty()) UBody(c.t("n.home.noApps"))
        if (c.dryRunNotice) DryRunCard(c)
        // 7.1: with `requireSignIn` and nothing verified signed in, one card replaces exactly the controls that start a task (typed, spoken, live).
        if (c.walled) AccountWall(c) else if (c.accessibilityOn) AskBox(c)
        if (c.answer.isNotEmpty()) AnswerView(c, c.answer)
        if (c.liveAvailable && !c.walled) LiveCard(c)
        if (c.captureAvailable) CaptureCard(c)
        UButton(c.t("ui.appsAria"), onClick = { c.navigate(Dest.Apps()) }, modifier = Modifier.fillMaxWidth())
        if (c.workflows.available) UButton(c.t("n.wf.open"), onClick = { c.workflows.open() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        UButton(c.t("n.home.activity"), onClick = { c.navigate(Dest.Activity) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
        UButton(c.t("settings.title"), onClick = { c.navigate(Dest.Settings) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
    }
}

/** While the mode is Dry-run nothing is tapped. Said where the person looks first, with the one button that changes it (the same setting as in Settings). */
@Composable
fun DryRunCard(c: AppController) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            USubheading(c.t("n.dryrun.title"))
            UBody(c.t("n.dryrun.body"))
            UButton(c.t("n.dryrun.switch", "mode" to c.actingModeLabel), onClick = { c.switchToActing() }, modifier = Modifier.fillMaxWidth())
        }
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

/**
 * Screenshots and recordings (A12, spec 4.12). The record buttons are touches in Updraft's own screen: they make the only [RecordRequest]s there are, and
 * Android then asks for its own permission each time. A finished capture waits here for Share or Delete; it is never sent to a model.
 */
@Composable
fun CaptureCard(c: AppController) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            USubheading(c.t("n.capture.title"))
            UBody(c.t("n.capture.body"))
            when (c.capturePhase) {
                RecordPhase.CONSENT -> UBody(c.t("n.capture.consent"))
                RecordPhase.RECORDING -> {
                    UBody(c.t("n.capture.recording"))
                    UButton(c.t("n.capture.stop"), onClick = { c.stopRecording() }, modifier = Modifier.fillMaxWidth())
                }
                else -> for (seconds in listOf(10, 20, 30)) {
                    UButton(c.t("n.capture.record", "seconds" to seconds), onClick = { c.record(RecordRequest.fromTouch(seconds)) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
                }
            }
            val pending = c.capturePending
            if (pending != null && c.capturePhase != RecordPhase.RECORDING && c.capturePhase != RecordPhase.CONSENT) {
                UBody(c.t(if (pending == CaptureKind.RECORDING) "n.capture.readyRecording" else "n.capture.readyShot"))
                UButton(c.t("n.capture.share"), onClick = { c.shareCapture() }, modifier = Modifier.fillMaxWidth())
                UButton(c.t("n.capture.delete"), onClick = { c.deleteCapture() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
            }
        }
    }
}
