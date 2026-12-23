package dev.updraft.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import dev.updraft.android.model.AppController
import dev.updraft.android.model.Dest

/** The whole UI: the theme, the direction of the language, and the screen the controller says is current. */
@Composable
fun UpdraftApp(c: AppController, observe: @Composable (LayoutDirection) -> Unit = {}) {
    UpdraftTheme(theme = c.settings.theme, rtl = c.rtl) {
        observe(LocalLayoutDirection.current)
        BackHandler(enabled = c.dest !is Dest.Home && c.dest !is Dest.Onboarding) { c.back() }
        when (val d = c.dest) {
            Dest.Home -> HomeScreen(c)
            is Dest.Onboarding -> OnboardingScreen(c, d.step)
            Dest.Disclosure -> DisclosureScreen(c)
            Dest.Settings -> SettingsScreen(c)
            Dest.Provider -> ProviderScreen(c)
            Dest.Realtime -> RealtimeScreen(c)
            is Dest.Apps -> AppsPanel(c, firstRun = false, focus = d.focus)
            Dest.Activity -> ActivityScreen(c)
            Dest.Language -> LanguageScreen(c)
            Dest.Diagnostics -> DiagnosticsScreen(c)
            Dest.Workflows -> WorkflowsScreen(c)
            Dest.WorkflowEditor -> WorkflowEditorScreen(c)
            Dest.Account -> AccountScreen(c)
        }
    }
}
