package dev.updraft.android.voice

import android.app.Application
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.UpdraftApplication
import dev.updraft.android.VoiceService
import dev.updraft.core.voice.StartTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The microphone service: foreground type microphone, started only behind a permit that a person's touch granted, never by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceServiceTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication
    private val rt get() = app.container.voice

    private fun start(action: String?): VoiceService {
        val intent = Intent(app, VoiceService::class.java).also { if (action != null) it.setAction(action) }
        val c = Robolectric.buildService(VoiceService::class.java, intent).create()
        c.get().onStartCommand(intent, 0, 1)
        return c.get()
    }

    @Test fun withoutAPermitTheServiceStopsAtOnceAndNeverGoesForeground() {
        val s = start(VoiceService.ACTION_START)
        assertTrue(shadowOf(s).isStoppedBySelf)
        assertNull(shadowOf(s).lastForegroundNotification)
        assertFalse(rt.isReady)
    }

    @Test fun aStartWithoutTheActionDoesNothing() {
        rt.permit.grant(StartTrigger.ASK_MIC, true)
        val s = start(null)
        assertTrue(shadowOf(s).isStoppedBySelf)
        assertNull(shadowOf(s).lastForegroundNotification)
        assertTrue("the permit is still there for a real start", rt.permit.consume())
    }

    @Test fun aPermitFromATouchMakesItAMicrophoneForegroundService() {
        assertTrue(rt.permit.grant(StartTrigger.PANEL_SWITCH, true))
        val s = start(VoiceService.ACTION_START)
        assertFalse(shadowOf(s).isStoppedBySelf)
        assertNotNull(shadowOf(s).lastForegroundNotification)
        assertTrue(rt.isReady)
        s.onDestroy()
        assertFalse(rt.isReady)
    }

    @Test fun thePermitWorksOnceSoARepeatedStartStops() {
        rt.permit.grant(StartTrigger.PILL_MIC, false)
        val first = start(VoiceService.ACTION_START)
        assertFalse(shadowOf(first).isStoppedBySelf)
        val again = start(VoiceService.ACTION_START)
        assertTrue(shadowOf(again).isStoppedBySelf)
        first.onDestroy()
    }

    @Test fun aBackgroundTriggerCannotGetAPermit() {
        for (t in listOf(StartTrigger.BOOT, StartTrigger.EXTERNAL_INTENT, StartTrigger.SCHEDULE, StartTrigger.WAKE_WORD, StartTrigger.MODEL_OUTPUT, StartTrigger.TILE, StartTrigger.NOTIFICATION_ACTION)) assertFalse(t.name, rt.permit.grant(t, true))
        val s = start(VoiceService.ACTION_START)
        assertTrue(shadowOf(s).isStoppedBySelf)
    }

    @Test fun theNotificationHasAButtonThatTurnsVoiceOff() {
        rt.permit.grant(StartTrigger.PANEL_SWITCH, true)
        val s = start(VoiceService.ACTION_START)
        val n = shadowOf(s).lastForegroundNotification
        assertEquals(1, n.actions.size)
        assertEquals(rt.let { app.container.overlayStrings().t("n.voice.off") }, n.actions[0].title.toString())
        s.onDestroy()
    }

    @Test fun theStopActionEndsTheService() {
        rt.permit.grant(StartTrigger.PANEL_SWITCH, true)
        val s = start(VoiceService.ACTION_START)
        val stop = Intent(app, VoiceService::class.java).setAction(VoiceService.ACTION_STOP)
        s.onStartCommand(stop, 0, 2)
        assertTrue(shadowOf(s).isStoppedBySelf)
        s.onDestroy()
    }

    @Test fun theServiceIsNotStickyAndNotBindable() {
        rt.permit.grant(StartTrigger.PANEL_SWITCH, true)
        val s = Robolectric.buildService(VoiceService::class.java).create().get()
        assertEquals(android.app.Service.START_NOT_STICKY, s.onStartCommand(Intent(app, VoiceService::class.java).setAction(VoiceService.ACTION_START), 0, 1))
        assertNull(s.onBind(null))
        s.onDestroy()
    }

    @Test fun theMergedManifestDeclaresItAsAMicrophoneServiceThatIsNotExported() {
        val info = app.packageManager.getServiceInfo(android.content.ComponentName(app, VoiceService::class.java), 0)
        assertFalse(info.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, info.foregroundServiceType)
    }
}
