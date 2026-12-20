package dev.updraft.android.overlay

import android.content.Context
import android.content.Intent
import dev.updraft.android.MainActivity

/**
 * The "Open Updraft" button of the Blocked card: starts Updraft's own screen, on a touch of the person on Updraft's own pill. The intent carries
 * nothing (no extra, no data): the activity never reads the intent that started it (D7).
 */
object PanelOpener {
    fun open(context: Context) {
        try {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: RuntimeException) {
            // nothing to open
        }
    }
}
