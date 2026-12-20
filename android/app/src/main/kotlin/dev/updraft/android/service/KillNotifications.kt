package dev.updraft.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.updraft.android.R
import dev.updraft.android.UpdraftTileService
import dev.updraft.core.i18n.I18n

/**
 * The ongoing notifications of the kill switch (docs/NATIVE-APPS-SPEC.md 4.6 rules 1 and 5): "Stop Updraft" while something runs and "End now" while
 * a hands-free session is on. The two actions are `PendingIntent.getService` to Updraft's own tile service, which is protected by the system's
 * `BIND_QUICK_SETTINGS_TILE` permission, so no other app can send them and the manifest gains no component (3.3). They are immutable, carry a fixed
 * action and nothing else, and can only end something.
 *
 * Posting needs the notification permission; when the person has not granted it nothing is posted and the other kill switches still work.
 */
class KillNotifications(private val context: Context, private val strings: () -> I18n) {
    private val manager: NotificationManager? = context.getSystemService(NotificationManager::class.java)

    private fun ensureChannel(s: I18n) {
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL, s.t("n.kill.channel"), NotificationManager.IMPORTANCE_LOW).also { it.description = s.t("n.kill.channelDetail") },
        )
    }

    private fun action(code: Int, action: String, label: String): Notification.Action {
        val intent = Intent(context, UpdraftTileService::class.java).setAction(action)
        val pi = PendingIntent.getService(context, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(null, label, pi).build()
    }

    private fun base(s: I18n, title: String, text: String?, act: Notification.Action): Notification {
        val b = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(act)
        if (text != null) b.setContentText(text)
        return b.build()
    }

    /** "Updraft is working", with Stop. */
    fun postRun() {
        val s = strings()
        ensureChannel(s)
        manager?.notify(ID_RUN, base(s, s.t("n.kill.title"), null, action(1, KillActions.STOP, s.t("n.kill.stop"))))
    }

    fun cancelRun() { manager?.cancel(ID_RUN) }

    /** "Hands-free session on", with End now. */
    fun postHandsFree(minutesLeft: Int) {
        val s = strings()
        ensureChannel(s)
        manager?.notify(ID_HANDS_FREE, base(s, s.t("n.kill.handsFreeTitle"), s.t("n.kill.handsFreeText", mapOf("minutes" to minutesLeft)), action(2, KillActions.END_HANDS_FREE, s.t("n.kill.endNow"))))
    }

    fun cancelHandsFree() { manager?.cancel(ID_HANDS_FREE) }

    companion object {
        const val CHANNEL = "updraft-control"
        const val ID_RUN = 7101
        const val ID_HANDS_FREE = 7102
    }
}
