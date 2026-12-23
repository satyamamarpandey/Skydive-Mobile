package dev.updraft.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.updraft.android.model.AppController
import dev.updraft.android.model.OnboardStep

/** The prominent disclosure (docs/NATIVE-APPS-SPEC.md 7.7): what, which data, where it goes, what never happens; two buttons. */
fun disclosureNeverKey(accounts: Boolean): String = if (accounts) "n.disclosure.neverAccounts" else "n.disclosure.never"

@Composable
fun DisclosureScreen(c: AppController) {
    ScreenFrame(c, c.t("n.disclosure.title"), leading = if (c.dest is dev.updraft.android.model.Dest.Disclosure) ({ BackButton(c) }) else null) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                USubheading(c.t("n.disclosure.useHead"))
                UBody(c.t("n.disclosure.use"))
                USubheading(c.t("n.disclosure.dataHead"))
                UBody(c.t("n.disclosure.data"))
                USubheading(c.t("n.disclosure.whereHead"))
                UBody(c.t("n.disclosure.where"))
                USubheading(c.t("n.disclosure.neverHead"))
                // The sentence about the account only in a build that has accounts (docs/ACCOUNTS-SPEC.md 12.9, AC4).
                UBody(c.t(disclosureNeverKey(c.account != null)))
            }
        }
        UBody(c.t("n.disclosure.notNowHint"))
        UButton(c.t("n.disclosure.agree"), onClick = { c.agreeDisclosure() }, modifier = Modifier.fillMaxWidth())
        UButton(c.t("n.disclosure.notNow"), onClick = { c.declineDisclosure() }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.TONAL)
    }
}

@Composable
fun WelcomeScreen(c: AppController) {
    ScreenFrame(c, c.t("n.welcome.title")) {
        UBody(c.t("n.welcome.body"))
        UBody(c.t("n.welcome.hint"))
        UButton(c.t("n.continue"), onClick = { c.onboardingNext() }, modifier = Modifier.fillMaxWidth())
    }
}

/** The last question of onboarding, asked plainly: which mode to start in (Dry-run changes nothing, and a person must know that before choosing it). */
@Composable
fun ModeScreen(c: AppController) {
    ScreenFrame(c, c.t("n.onboard.mode.title")) {
        UBody(c.t("n.onboard.mode.body"))
        for (m in c.availableModes) UChoice(c.modeLabel(m), c.settings.mode == m, { c.setMode(m) }, detail = c.modeDetail(m))
        UBody(c.t("n.onboard.mode.later"))
        UButton(c.t("n.onboard.mode.start"), onClick = { c.onboardingNext() }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun OnboardingScreen(c: AppController, step: OnboardStep) {
    when (step) {
        OnboardStep.WELCOME -> WelcomeScreen(c)
        OnboardStep.DISCLOSURE -> DisclosureScreen(c)
        OnboardStep.PROVIDER -> ProviderScreen(c, onboarding = true)
        OnboardStep.APPS -> AppsPanel(c, firstRun = true)
        OnboardStep.MODE -> ModeScreen(c)
        OnboardStep.ACCOUNT -> AccountOnboardingScreen(c)
    }
}
