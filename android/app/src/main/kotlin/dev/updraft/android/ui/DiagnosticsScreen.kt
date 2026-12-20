package dev.updraft.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.updraft.android.BuildConfig
import dev.updraft.android.model.AppController

/** Facts about this install, kept on the phone. No keys, no task text, no screen content, no app names (docs 7.5). */
@Composable
fun DiagnosticsScreen(c: AppController) {
    ScreenFrame(c, c.t("settings.diag.title"), leading = { BackButton(c) }) {
        UBody(c.t("n.diag.hint"))
        for ((k, v) in c.diagnostics(BuildConfig.VERSION_NAME, BuildConfig.FLAVOR)) {
            val label = if (k.startsWith("perf.")) "${c.t("n.diag.perf")}: ${k.removePrefix("perf.")}" else c.t("n.diag.$k")
            Row(
                Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "$label: $v" },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(v, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
