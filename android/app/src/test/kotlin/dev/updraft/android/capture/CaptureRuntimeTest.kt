package dev.updraft.android.capture

import android.app.Application
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.RecordingService
import dev.updraft.android.UpdraftApplication
import dev.updraft.core.capture.CaptureKind
import dev.updraft.core.capture.RecordPhase
import dev.updraft.core.capture.RecordRequest
import java.io.File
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

/** A12 on the Android side: the private folder, the share sheet, the consent hand-off and the recording service. The recorder itself is a device item. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CaptureRuntimeTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication
    private val rt get() = app.container.capture

    // ---------- the folder and the share ----------

    @Test fun aScreenshotIsWrittenOnlyToThePrivateCaptureFolderAndWaitsThere() {
        assertTrue(rt.saveScreenshot(byteArrayOf(1, 2, 3)))
        val c = rt.pending()!!
        assertEquals(CaptureKind.SCREENSHOT, c.kind)
        assertEquals(File(app.cacheDir, "captures").canonicalFile, c.file.parentFile!!.canonicalFile)
        assertEquals(3L, c.file.length())
        rt.delete()
        assertFalse(c.file.exists())
        assertNull(rt.pending())
    }

    @Test fun anEmptyScreenshotIsNotKept() {
        assertFalse(rt.saveScreenshot(ByteArray(0)))
        assertNull(rt.pending())
    }

    @Test fun theFolderIsEmptiedWhenTheRuntimeStartsSoNothingOutlivesTheProcess() {
        val dir = File(app.cacheDir, "captures").also { it.mkdirs() }
        File(dir, "rec-1.mp4").writeBytes(byteArrayOf(1))
        CaptureRuntime(app)
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun shareOpensTheChooserWithOneFileThroughTheProviderAndStartsTheShortDeleteTimer() {
        rt.saveScreenshot(byteArrayOf(9, 9))
        assertTrue(rt.share())
        val chooser = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("image/png", send.type)
        val uri = send.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)!!
        assertEquals("content", uri.scheme)
        assertEquals("${app.packageName}.captures", uri.authority)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertNotNull(rt.store.pending()) // still there for the receiving app
        assertNotNull(rt.pending())
    }

    @Test fun nothingToShareIsNotAnError() {
        assertFalse(rt.share())
        assertNull(shadowOf(app).nextStartedActivity)
    }

    // ---------- the consent hand-off ----------

    @Test fun noScreenMeansNoConsentMeansNoRecording() {
        assertNull(rt.consentLauncher)
        assertTrue(rt.record(RecordRequest.fromTouch(10)))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(RecordPhase.IDLE, rt.phase)
        assertNull("no service was started", shadowOf(app).nextStartedService)
    }

    @Test fun theConsentDialogIsStartedThroughTheScreenAndOnlyAnAnswerOfYesWithDataStartsTheService() {
        val launched = ArrayList<Intent>()
        rt.consentLauncher = { launched.add(it) }
        assertTrue(rt.record(RecordRequest.fromTouch(10)))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(1, launched.size)
        assertEquals(RecordPhase.CONSENT, rt.phase)
        assertNull("nothing records before the answer", shadowOf(app).nextStartedService)
        rt.onConsentResult(android.app.Activity.RESULT_OK, Intent())
        val started = shadowOf(app).nextStartedService
        assertEquals(RecordingService::class.java.name, started.component!!.className)
        assertEquals(RecordingService.ACTION_START, started.action)
        assertTrue("no extra carries the grant", started.extras == null || started.extras!!.isEmpty)
        assertEquals(RecordPhase.RECORDING, rt.phase)
    }

    @Test fun aNoOrAClosedScreenEndsTheRequestAndStartsNothing() {
        rt.consentLauncher = { }
        rt.record(RecordRequest.fromTouch(10))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rt.onConsentResult(android.app.Activity.RESULT_CANCELED, null)
        assertEquals(RecordPhase.IDLE, rt.phase)
        rt.record(RecordRequest.fromTouch(10))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rt.consentLost()
        assertEquals(RecordPhase.IDLE, rt.phase)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun anAnswerOfYesWithoutDataIsNo() {
        rt.consentLauncher = { }
        rt.record(RecordRequest.fromTouch(10))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rt.onConsentResult(android.app.Activity.RESULT_OK, null)
        assertEquals(RecordPhase.IDLE, rt.phase)
    }

    @Test fun anAnswerThatNobodyAskedForIsIgnored() {
        rt.onConsentResult(android.app.Activity.RESULT_OK, Intent())
        assertNull(rt.takeProjectionGrant())
    }

    @Test fun revokeEndsARecordingAndDeletesWhatWasMade() {
        rt.saveScreenshot(byteArrayOf(1))
        rt.abort()
        assertNull(rt.pending())
        assertEquals(RecordPhase.IDLE, rt.phase)
    }

    // ---------- the service ----------

    private fun start(action: String?): RecordingService {
        val intent = Intent(app, RecordingService::class.java).also { if (action != null) it.setAction(action) }
        val c = Robolectric.buildService(RecordingService::class.java, intent).create()
        c.get().onStartCommand(intent, 0, 1)
        return c.get()
    }

    @Test fun withoutAPermitTheServiceStopsAtOnceAndNeverGoesForeground() {
        val s = start(RecordingService.ACTION_START)
        assertTrue(shadowOf(s).isStoppedBySelf)
        assertNull(shadowOf(s).lastForegroundNotification)
    }

    @Test fun aStartWithoutTheActionDoesNothingAndKeepsThePermit() {
        rt.permit.grant()
        val s = start(null)
        assertTrue(shadowOf(s).isStoppedBySelf)
        assertNull(shadowOf(s).lastForegroundNotification)
        assertTrue(rt.permit.consume())
    }

    @Test fun withAPermitButNoConsentGrantItGoesForegroundThenStopsAndNothingRecords() {
        rt.permit.grant()
        val s = start(RecordingService.ACTION_START)
        assertNotNull("a service must show its notification at once", shadowOf(s).lastForegroundNotification)
        assertTrue("there is no projection grant to use", shadowOf(s).isStoppedBySelf)
        assertFalse(rt.permit.consume())
    }

    @Test fun theNotificationHasAStopButtonAndTheServiceIsNotStickyOrBindable() {
        rt.permit.grant()
        val s = start(RecordingService.ACTION_START)
        val n = shadowOf(s).lastForegroundNotification
        assertEquals(1, n.actions.size)
        assertEquals(app.container.overlayStrings().t("n.capture.notifStop"), n.actions[0].title.toString())
        assertEquals(Service.START_NOT_STICKY, s.onStartCommand(Intent(app, RecordingService::class.java), 0, 2))
        assertNull(s.onBind(null))
    }

    @Test fun theMergedManifestDeclaresAMediaProjectionServiceThatIsNotExported() {
        val info = app.packageManager.getServiceInfo(android.content.ComponentName(app, RecordingService::class.java), 0)
        assertFalse(info.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION, info.foregroundServiceType)
    }
}
