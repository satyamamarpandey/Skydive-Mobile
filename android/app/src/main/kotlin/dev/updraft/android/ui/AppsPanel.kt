package dev.updraft.android.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.updraft.android.model.AppController
import dev.updraft.android.model.ScanState
import dev.updraft.android.model.isolate
import dev.updraft.core.policy.AppCategory
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.Caps
import dev.updraft.core.policy.DeviceCap
import dev.updraft.core.policy.InstalledApp

/**
 * The Apps and permissions panel (docs/ARCHITECTURE.md 6.2 on a real phone, spec 6.1 and 6.2). Changes apply and save at once; there
 * is no Save button, only Done. Everything is off until the person turns it on (D1); a row has a switch and, separately, an
 * expander; capability switches are off-limits while the app is off; a high-risk capability says "asks every time".
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppsPanel(c: AppController, firstRun: Boolean = false, focus: String? = null) {
    val on = c.t("apps.on")
    val off = c.t("apps.off")
    var expanded by remember { mutableStateOf(if (focus != null) setOf(focus) else emptySet<String>()) }
    var showAll by remember { mutableStateOf(false) }
    ScreenFrame(
        c, c.t("apps.title"),
        leading = if (firstRun) null else ({ BackButton(c) }),
        trailing = {
            if (c.running) UButton(c.t("apps.stop"), onClick = { c.stopRun() }, kind = ButtonKind.TONAL)
            UButton(c.t("apps.done"), onClick = { c.closeApps() }, kind = ButtonKind.TEXT)
        },
    ) {
        UBody(c.t("n.apps.intro"))
        ULiveLine(c.announcement)

        if (firstRun) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    UButton(c.t("apps.recommended"), onClick = { c.allowRecommended() }, modifier = Modifier.fillMaxWidth())
                    UButton(c.t("apps.choose"), onClick = { c.closeApps() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
                    UBody(c.t("n.apps.recommendedHint"))
                }
            }
        }

        USubheading(c.t("apps.device.title"))
        USwitchRow(c.t("device.microphone.label"), c.permissions.device.microphone, { c.toggleDevice("microphone", it) }, on, off, detail = c.t("n.device.microphone.desc"))
        USwitchRow(c.t("device.screenCapture.label"), c.permissions.device.screenCapture, { c.toggleDevice("screenCapture", it) }, on, off, detail = c.t("n.device.screenCapture.desc"))

        // "This phone" (docs/PHONE-COVERAGE-SPEC.md 5.2): the controls that belong to no app. Every one is off until it is turned on here, by touch.
        USubheading(c.t("n.controls.title"))
        UBody(c.t("n.controls.intro"))
        for (cap in DeviceCap.entries) {
            USwitchRow(c.t("n.controls.${cap.id}.label"), c.permissions.controls.has(cap), { c.toggleControl(cap, it) }, on, off, detail = c.t("n.controls.${cap.id}.desc"))
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                USubheading(c.t("n.apps.phoneTitle"))
                val scannedAt = isoToMs(c.permissions.scannedAt)
                if (scannedAt != null) UBody(c.t("apps.scanned", "when" to agoText(c, scannedAt, System.currentTimeMillis()), "count" to c.registry.apps.size))
            }
            UButton(c.t("apps.scan"), onClick = { c.scan() }, kind = ButtonKind.TONAL)
        }
        when (val st = c.scanState) {
            ScanState.Scanning -> ULiveLine(c.t("apps.scanning"))
            is ScanState.Done -> ULiveLine(st.message)
            ScanState.Idle -> Unit
        }

        if (c.registry.apps.isEmpty()) UBody(c.t("n.apps.none"))
        for ((group, apps) in c.registry.grouped()) {
            USubheading(c.t(if (group.id == "sensitive") "cat.sensitive" else "n.group.${group.id}"))
            for (app in apps) {
                AppRow(c, app, expanded = app.pkg in expanded, onToggleExpand = {
                    expanded = if (app.pkg in expanded) expanded - app.pkg else expanded + app.pkg
                }, focused = app.pkg == focus)
            }
        }

        USubheading(c.t("apps.activity.title"))
        val entries = c.recentActivity(limit = if (showAll) 100 else 5)
        if (entries.isEmpty()) UBody(c.t("apps.activity.empty"))
        for (e in entries) ActivityLine(c, e)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UButton(c.t(if (showAll) "apps.activity.fewer" else "apps.activity.all"), onClick = { showAll = !showAll }, kind = ButtonKind.TEXT)
            UButton(c.t("apps.activity.clear"), onClick = { c.clearActivity() }, kind = ButtonKind.TEXT)
        }

        UButton(c.t(if (c.revokeArmed) "apps.revoke.confirm" else "apps.revoke"), onClick = { c.revokeTap() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppRow(c: AppController, app: InstalledApp, expanded: Boolean, onToggleExpand: () -> Unit, focused: Boolean) {
    val on = c.t("apps.on")
    val off = c.t("apps.off")
    val grant = c.permissions.apps[app.pkg]
    val enabled = c.permissions.appEnabled(app.pkg)
    val sensitive = c.appCategory(app.pkg) == AppCategory.SENSITIVE
    val name = isolate(app.label)
    val summary = c.policy.summary(c.permissions, app.pkg, off = c.t("apps.off"), none = c.t("apps.noActions")) { c.t("caps.${it.id}.label") }
    val requester = remember { BringIntoViewRequester() }
    if (focused) LaunchedEffect(Unit) { requester.bringIntoView() }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(requester)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppIcon(app.pkg, app.label)
            Column(Modifier.weight(1f)) {
                USwitchRow(
                    label = name, checked = enabled, onChange = { c.toggleApp(app.pkg, it) }, onWord = on, offWord = off,
                    detail = summary + (if (grant?.isNew == true) " · " + c.t("apps.new") else "") + (if (sensitive) " · " + c.t("cat.sensitive") else ""),
                    description = name + ". " + summary,
                )
            }
            UExpander(c.t("apps.permissions", "name" to name), expanded, onToggleExpand, c.t("n.apps.expanded"), c.t("n.apps.collapsed"))
        }
        if (expanded) {
            Card(
                Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp).semantics { contentDescription = c.t("apps.permissions", "name" to name) },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (sensitive) UBody(c.t("n.apps.sensitiveWarning"))
                    if (!enabled) UBody(c.t("apps.turnOnFirst", "name" to name))
                    for (cap in Cap.entries) {
                        val high = cap in Caps.highRisk
                        val detail = c.t("n.caps.${cap.id}.desc") + if (high) " · " + c.t("apps.asks") else ""
                        USwitchRow(
                            label = c.t("caps.${cap.id}.label"), checked = enabled && c.permissions.can(c.registry, app.pkg, cap),
                            onChange = { c.toggleCap(app.pkg, cap, it) }, onWord = on, offWord = off, enabled = enabled, detail = detail,
                            description = c.t("caps.${cap.id}.label") + if (high) ". " + c.t("apps.asks") else "",
                        )
                    }
                    USwitchRow(
                        c.t("n.apps.markSensitive"), app.pkg in c.userSensitive, { c.markSensitive(app.pkg, it) }, on, off,
                        enabled = !c.registry.rules.isSensitive(app.pkg), detail = c.t("n.apps.markSensitive.detail"),
                    )
                    USubheading(c.t("apps.activity.recent"))
                    val recent = c.recentActivity(app.pkg, 3)
                    if (recent.isEmpty()) UBody(c.t("apps.activity.empty"))
                    for (e in recent) ActivityLine(c, e)
                }
            }
        }
    }
}

@Composable
internal fun ActivityLine(c: AppController, e: dev.updraft.core.audit.AuditEntry) {
    val outcomeKey = "apps.out.${e.outcome}"
    val outcome = if (c.strings.has(outcomeKey)) c.t(outcomeKey) else e.outcome
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(agoText(c, e.t, System.currentTimeMillis()), style = MaterialTheme.typography.labelMedium)
        Text(outcome, style = MaterialTheme.typography.labelMedium)
        ModelText(e.desc, Modifier.weight(1f))
    }
}
