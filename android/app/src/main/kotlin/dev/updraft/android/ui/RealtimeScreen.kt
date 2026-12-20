package dev.updraft.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.updraft.android.model.AppController
import dev.updraft.core.provider.ProviderId

/**
 * Live voice (A14, spec 4.9): the provider, its key, and the consent sheet. The sheet shows exactly [dev.updraft.core.realtime.RealtimeConsent.copy]: the
 * provider's host and that the microphone and the screen text stream to it. The consent is its own, apart from the text provider's, and is bound to that host.
 */
@Composable
fun RealtimeScreen(c: AppController) {
    SecureWindow()
    val s = c.settings
    ScreenFrame(c, c.t("n.live.title"), leading = { BackButton(c) }) {
        UBody(c.t("n.live.intro"))
        UBody(c.t(if (c.liveCanAct) "n.live.actFull" else "n.live.actPlay"))
        USubheading(c.t("n.live.provider"))
        UChoice(c.t("n.live.none"), s.realtimeProvider.isEmpty(), { c.setRealtimeProvider("") })
        for (spec in c.realtimeProviders) UChoice(spec.label, s.realtimeProvider == spec.id.id, { c.setRealtimeProvider(spec.id.id) }, detail = spec.host)
        val p = s.realtime()
        if (p != null) {
            val provider = ProviderId.of(p.id)
            if (provider != null) {
                var shown by remember(provider, c.keysEpoch) { mutableStateOf(c.keyFor(provider)) }
                UTextField(c.t("settings.key"), shown, { shown = it; c.setKey(provider, it) }, secret = true, hint = c.t("n.live.keyHint", "provider" to spec(c, p.id)))
            }
            val copy = c.realtimeConsentCopy()
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    USubheading(c.t("n.live.consentTitle"))
                    if (copy != null) UBody(copy)
                    if (c.hasRealtimeConsent) {
                        UButton(c.t("n.provider.revoke"), onClick = { c.revokeRealtimeConsent() }, kind = ButtonKind.TONAL)
                    } else {
                        UButton(c.t("consent.yes"), onClick = { c.grantRealtimeConsent() }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

private fun spec(c: AppController, id: String): String = c.realtimeProviders.firstOrNull { it.id.id == id }?.label ?: id

/** The Home card of a live conversation: "Talk live" (a touch starts it) or "End" while it is on, and how the last one ended. */
@Composable
fun LiveCard(c: AppController) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            USubheading(c.t("n.live.title"))
            if (c.liveOn) {
                UBody(c.t("n.live.on"))
                UButton(c.t("n.live.end"), onClick = { c.endLive() }, modifier = Modifier.fillMaxWidth())
            } else {
                UBody(c.t(if (c.liveCanAct) "n.live.bodyFull" else "n.live.bodyPlay"))
                UButton(c.t("n.live.talk"), onClick = { c.talkLive() }, modifier = Modifier.fillMaxWidth())
                if (c.liveNote.isNotEmpty()) UBody(c.liveNote)
            }
        }
    }
}
