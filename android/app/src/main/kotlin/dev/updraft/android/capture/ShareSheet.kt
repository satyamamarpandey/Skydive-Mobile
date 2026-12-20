package dev.updraft.android.capture

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dev.updraft.core.capture.Capture

/**
 * The system share sheet for the one capture the person made, on their touch of Share in Updraft's own screen. The file is handed over through the
 * non-exported [FileProvider] (read permission for the receiving app only, for this one file); nothing else is ever shared.
 */
object ShareSheet {
    fun share(context: Context, capture: Capture): Boolean {
        val uri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.captures", capture.file)
        } catch (_: IllegalArgumentException) {
            return false
        }
        val send = Intent(Intent.ACTION_SEND)
            .setType(capture.kind.mime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return try {
            context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: RuntimeException) {
            false
        }
    }
}
