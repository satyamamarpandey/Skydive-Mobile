package dev.updraft.android.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.updraft.android.model.AppController

/** The activity log viewer. Each line is plain text; its description may hold a name read from another app's screen. */
@Composable
fun ActivityScreen(c: AppController) {
    var all by remember { mutableStateOf(false) }
    val entries = c.recentActivity(limit = if (all) 1000 else 30)
    ScreenFrame(c, c.t("apps.activity.title"), leading = { BackButton(c) }) {
        UBody(c.t("n.activity.hint"))
        if (entries.isEmpty()) UBody(c.t("apps.activity.empty"))
        for (e in entries) ActivityLine(c, e)
        Row {
            UButton(c.t(if (all) "apps.activity.fewer" else "apps.activity.all"), onClick = { all = !all }, kind = ButtonKind.TEXT)
            UButton(c.t("apps.activity.clear"), onClick = { c.clearActivity() }, kind = ButtonKind.TEXT)
        }
        ULiveLine(c.announcement)
    }
}
