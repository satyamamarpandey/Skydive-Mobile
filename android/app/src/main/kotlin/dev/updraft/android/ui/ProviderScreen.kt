package dev.updraft.android.ui

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.updraft.android.model.AppController
import dev.updraft.core.provider.AzureHost
import dev.updraft.core.provider.Catalog
import dev.updraft.core.provider.HostRules
import dev.updraft.core.provider.ProviderId
import kotlinx.coroutines.launch

/** Keeps the window out of screenshots and the recents list while a key can be on screen. */
@Composable
fun SecureWindow() {
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

@Composable
fun ProviderScreen(c: AppController, onboarding: Boolean = false) {
    SecureWindow()
    val scope = rememberCoroutineScope()
    val s = c.settings
    val on = c.t("apps.on")
    val off = c.t("apps.off")
    val spec = Catalog.spec(s.provider)
    ScreenFrame(c, c.t("settings.provider"), leading = if (onboarding) null else ({ BackButton(c) })) {
        for (p in Catalog.all) {
            UChoice(p.label, s.provider == p.id, { c.selectProvider(p.id) }, detail = if (p.id == ProviderId.DEMO) c.t("egress.demo") else null)
        }
        if (s.provider == ProviderId.DEMO) {
            UBody(c.t("n.provider.demoNote"))
        } else {
            val provider = s.provider
            var model by remember(provider) { mutableStateOf(s.models[provider.id] ?: "") }
            UTextField(
                c.t("settings.model"), model,
                { model = it; c.setModel(provider, it) },
                hint = c.t("n.provider.modelHint", "model" to spec.defaultModel.ifEmpty { "-" }),
                error = if (model.isNotEmpty() && !HostRules.validModel(provider, model)) c.t("n.provider.modelBad") else null,
            )
            if (provider == ProviderId.CUSTOM_HTTPS || provider == ProviderId.LAN) {
                var url by remember(provider) { mutableStateOf(s.baseUrls[provider.id] ?: "") }
                val valid = c.baseUrlAllowed(provider, url)
                UTextField(
                    c.t("n.provider.address"), url, { url = it; if (c.baseUrlAllowed(provider, it)) c.setBaseUrl(provider, it) }, keyboardType = KeyboardType.Uri,
                    error = if (!valid) c.t(if (provider == ProviderId.LAN) "n.provider.lanBad" else "n.provider.httpsBad") else null,
                    hint = c.t(if (provider == ProviderId.LAN) "n.provider.lanHint" else "n.provider.httpsHint"),
                )
            }
            if (provider == ProviderId.AZURE) {
                var resource by remember { mutableStateOf(s.azure.resource) }
                val valid = resource.isEmpty() || HostRules.validAzureResource(resource)
                UTextField(
                    c.t("n.provider.azureResource"), resource, { resource = it; c.setAzure(it, s.azure.host) },
                    error = if (!valid) c.t("n.provider.azureBad") else null,
                )
                UChoice(AzureHost.OPENAI.suffix, s.azure.host == AzureHost.OPENAI, { c.setAzure(resource, AzureHost.OPENAI) })
                UChoice(AzureHost.SERVICES.suffix, s.azure.host == AzureHost.SERVICES, { c.setAzure(resource, AzureHost.SERVICES) })
            }
            if (c.walled && !onboarding && (spec.needsKey || provider == ProviderId.LAN)) {
                // 7.1: adding a provider key is behind the wall (deleting one is not: "Forget keys" in Settings stays).
                UBody(c.t("n.account.wall.keyNote"))
                UButton(c.t("account.signIn"), onClick = { c.navigate(dev.updraft.android.model.Dest.Account) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
            } else if (spec.needsKey || provider == ProviderId.LAN) {
                var shown by remember(provider, c.keysEpoch) { mutableStateOf(c.keyFor(provider)) }
                UTextField(
                    c.t("settings.key"), shown, { shown = it; c.setKey(provider, it) }, secret = true,
                    hint = c.t(if (s.rememberKeys) "settings.keyPlaceholderSaved" else "n.provider.keySession"),
                )
                spec.keyUrl?.let { UBody(c.t("settings.getKey", "host" to hostOf(it))) }
                if (provider == ProviderId.LAN) {
                    UBody(c.t("n.provider.lanWarn"))
                    USwitchRow(c.t("n.provider.lanSendKey"), s.lanSendKey, { c.setLanSendKey(it) }, on, off, detail = c.t("n.provider.lanSendKey.detail"))
                }
                USwitchRow(
                    c.t("settings.remember"), s.rememberKeys, { c.setRememberKeys(it) }, on, off,
                    detail = c.t(if (s.rememberKeys) "n.keys.rememberOn" else "settings.rememberOff"),
                )
                USwitchRow(
                    c.t("n.keys.requireUnlock"), s.requireUnlock, { want -> scope.launch { c.setRequireUnlock(want) } }, on, off,
                    enabled = s.rememberKeys, detail = c.t("n.keys.requireUnlock.detail"),
                )
                UBody(c.t("n.keys.limits"))
                USubheading(c.t("settings.tips.title"))
                for (i in 1..5) UBody("$i. " + c.t("settings.tips.$i"))
            }
            val host = c.consentHost()
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    USubheading(c.t("consent.title"))
                    if (host == null) {
                        UBody(c.t("n.provider.needAddress"))
                    } else if (s.hasConsent()) {
                        UBody(c.t("n.egress.remote", "host" to host))
                        UButton(c.t("n.provider.revoke"), onClick = { c.revokeConsent() }, kind = ButtonKind.TONAL)
                    } else {
                        UBody(c.t("n.egress.remote", "host" to host))
                        UButton(c.t("consent.yes"), onClick = { c.grantConsent() }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        if (onboarding) UButton(c.t("n.continue"), onClick = { c.onboardingNext() }, modifier = Modifier.fillMaxWidth())
    }
}

private fun hostOf(url: String): String = url.substringAfter("://").substringBefore('/')
