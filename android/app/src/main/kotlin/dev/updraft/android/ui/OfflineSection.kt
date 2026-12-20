package dev.updraft.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.updraft.android.model.AppController
import dev.updraft.core.offline.DownloadRequest
import dev.updraft.core.offline.PackKind
import dev.updraft.core.offline.PackStatus

/**
 * The on-device model (A15). The caller shows it only when [AppController.offlineVisible]: a runtime and a pinned model must both exist, otherwise the
 * section is absent, not disabled. Download is a tap here and nowhere else: [DownloadRequest.fromTouch] is called in this file only.
 */
@Composable
fun OfflineSection(c: AppController) {
    LaunchedEffect(Unit) { c.refreshOffline() }
    val on = c.t("apps.on")
    val off = c.t("apps.off")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            USubheading(c.t("n.offline.title"))
            UBody(c.t("n.offline.intro"))
            for (v in c.offlinePacks) {
                val p = v.pack
                UBody(c.t("n.offline.pack", "label" to p.label, "license" to p.license, "mb" to p.totalBytes / 1_000_000, "host" to p.hosts.joinToString(", ")))
                if (p.licenseNote.isNotEmpty()) UBody(p.licenseNote)
                when (v.status) {
                    PackStatus.NotInstalled -> {
                        UBody(c.t("n.offline.notInstalled"))
                        UButton(c.t("n.offline.download", "label" to p.label), onClick = { c.downloadPack(DownloadRequest.fromTouch(p.id)) }, modifier = Modifier.fillMaxWidth(), enabled = c.offlineBusy.isEmpty())
                    }
                    is PackStatus.Corrupt -> {
                        UBody(c.t("n.offline.corrupt"))
                        UButton(c.t("n.offline.delete", "label" to p.label), onClick = { c.deletePack(p.id) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
                    }
                    PackStatus.Verified -> {
                        UBody(c.t("n.offline.verified"))
                        if (p.kind == PackKind.LLM) UButton(c.t("n.offline.evaluate"), onClick = { c.evaluateOffline() }, modifier = Modifier.fillMaxWidth(), enabled = c.offlineBusy.isEmpty())
                        UButton(c.t("n.offline.delete", "label" to p.label), onClick = { c.deletePack(p.id) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
                    }
                }
            }
            UBody(c.t("n.offline.role.${c.offlineRole.name}"))
            if (c.offlineNote.isNotEmpty()) UBody(c.offlineNote)
            USwitchRow(c.t("n.offline.use"), c.settings.useOffline, { c.setUseOffline(it) }, on, off, enabled = c.offlineRole != dev.updraft.core.offline.OfflineRole.NONE, detail = c.t("n.offline.use.detail"))
        }
    }
}
