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
 * The microphone service (docs/NATIVE-APPS-SPEC.md 4.7): a foreground service of type `microphone` with a notification that says so, and a button that
 * turns voice off. It is not exported and has no intent filter. It starts only when it can take the one-time permit that code run by a person's touch
 * (the switch, the ask box's mic, the status pill's mic) granted a moment before; a start the system repeats, a stray intent from this process, a restart
 * after the process died or a reboot finds no permit, and the service stops at once. `START_NOT_STICKY` keeps the system from restarting it.
 *
 * It owns no audio: the hub and the recogniser live in [dev.updraft.android.voice.VoiceRuntime]. This service is what lets the microphone keep working
 * while another app is in front.
 */
class VoiceService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val rt = (application as? UpdraftApplication)?.container?.voice
        when {
            intent?.action == ACTION_STOP -> { rt?.closeMic(); stopSelf(startId) }
            intent?.action == ACTION_START && rt != null && rt.permit.consume() -> {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                rt.serviceUp(true)
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        (application as? UpdraftApplication)?.container?.voice?.serviceUp(false)
        super.onDestroy()
    }

    private fun notification(): Notification {
        val s = (application as UpdraftApplication).container.overlayStrings()
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, s.t("n.voice.channel"), NotificationManager.IMPORTANCE_LOW).also { it.description = s.t("n.voice.channelDetail") },
        )
        val off = PendingIntent.getService(this, 3, Intent(this, VoiceService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 4, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(s.t("n.voice.title"))
            .setContentText(s.t("n.voice.text"))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, s.t("n.voice.off"), off).build())
            .build()
    }

    companion object {
        const val ACTION_START = "dev.updraft.android.action.VOICE_START"
        const val ACTION_STOP = "dev.updraft.android.action.VOICE_STOP"
        const val CHANNEL = "updraft-voice"
        const val NOTIFICATION_ID = 7103
    }
}
