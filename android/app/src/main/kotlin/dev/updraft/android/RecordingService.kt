package dev.updraft.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * The screen-recording service (docs/NATIVE-APPS-SPEC.md 4.12): a foreground service of type `mediaProjection`, not exported, with no intent filter. It
 * starts a recording only when it can take the one-time permit that the recorder granted a moment after the person answered the system consent dialog
 * (so a stray start, a restart after the process died or an intent from anywhere else finds none and the service stops at once). The notification says
 * the screen is being recorded and has a Stop button. The recording stops by itself at the length asked for (at most 30 s).
 */
class RecordingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val rt = (application as? UpdraftApplication)?.container?.capture
        when {
            intent?.action == ACTION_STOP -> { rt?.controller?.stop(); stopSelf(startId) }
            intent?.action == ACTION_START && rt != null && rt.permit.consume() -> {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                if (!rt.recorder.begin()) { rt.recorder.serviceGone(); stopSelf(startId) }
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        (application as? UpdraftApplication)?.container?.capture?.recorder?.serviceGone()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val s = (application as UpdraftApplication).container.overlayStrings()
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, s.t("n.capture.channel"), NotificationManager.IMPORTANCE_LOW).also { it.description = s.t("n.capture.channelDetail") },
        )
        val stop = PendingIntent.getService(this, 5, Intent(this, RecordingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(s.t("n.capture.notifTitle"))
            .setContentText(s.t("n.capture.notifText"))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, s.t("n.capture.notifStop"), stop).build())
            .build()
    }

    companion object {
        const val ACTION_START = "dev.updraft.android.action.RECORD_START"
        const val ACTION_STOP = "dev.updraft.android.action.RECORD_STOP"
        const val CHANNEL = "updraft-capture"
        const val NOTIFICATION_ID = 7104
    }
}
