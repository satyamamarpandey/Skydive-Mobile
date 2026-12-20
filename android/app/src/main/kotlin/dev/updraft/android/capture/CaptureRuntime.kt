package dev.updraft.android.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import dev.updraft.android.RecordingService
import dev.updraft.android.model.CapturePort
import dev.updraft.android.model.CaptureUi
import dev.updraft.android.service.AndroidScreenState
import dev.updraft.core.capture.Capture
import dev.updraft.core.capture.CaptureKind
import dev.updraft.core.capture.CaptureStore
import dev.updraft.core.capture.RecordPermit
import dev.updraft.core.capture.RecordPhase
import dev.updraft.core.capture.RecordRequest
import dev.updraft.core.capture.RecordingController
import dev.updraft.core.capture.ScreenRecorder
import java.io.File

/**
 * Screenshots of the person's own command and screen recordings (docs/NATIVE-APPS-SPEC.md 4.12): the private cache folder, the recording controller
 * and its MediaProjection recorder, the share. Everything starts from a touch in Updraft's own screens ([record]) or the person's own spoken or typed
 * "take a screenshot" ([saveScreenshot]); nothing here is reachable from a model. Files live in `cacheDir/captures` only, the folder is emptied when
 * the process starts, and a file is deleted when the person deletes it, a short time after they shared it, or after ten minutes.
 */
class CaptureRuntime(private val context: Context) : CapturePort {
    private val main = Handler(Looper.getMainLooper())
    val dir = File(context.cacheDir, DIR)
    val store = CaptureStore(dir).also { it.sweep() }
    val permit = RecordPermit()
    val recorder = AndroidScreenRecorder(context, this)
    val controller = RecordingController(recorder, store, AndroidScreenState(context), onPhase = { changed() })

    @Volatile private var listener: CaptureUi? = null

    /** Set by the activity that is on screen: how the system consent dialog is started. Null: no screen, so no consent, so no recording. */
    @Volatile var consentLauncher: ((Intent) -> Unit)? = null

    private val tick = object : Runnable {
        override fun run() {
            controller.tick()
            store.purge()
            changed()
            if (store.pending() != null || controller.phase != RecordPhase.IDLE) main.postDelayed(this, TICK_MS)
        }
    }

    private fun changed() {
        main.post { listener?.changed() }
        main.removeCallbacks(tick)
        main.postDelayed(tick, TICK_MS)
    }

    // ----- CapturePort: what the screens call -----

    override fun setListener(l: CaptureUi?) { listener = l; if (l != null) l.changed() }
    override val phase: RecordPhase get() = controller.phase
    override fun pending(): Capture? = store.pending()

    override fun record(r: RecordRequest): Boolean = controller.begin(r)
    override fun stopRecording() { controller.stop() }

    override fun share(): Boolean {
        val c = store.pending() ?: return false
        if (!ShareSheet.share(context, c)) return false
        store.markShared()
        changed()
        return true
    }

    override fun delete() { store.delete(); controller.cleared(); changed() }

    /** The kill switch's revoke and Stop: a recording in progress ends and everything made is deleted. */
    fun abort() { controller.abort(); changed() }

    /** A screenshot the person asked for: the PNG goes to the private folder and waits for share or delete. */
    fun saveScreenshot(png: ByteArray): Boolean {
        val f = store.reserve(CaptureKind.SCREENSHOT)
        return try {
            f.writeBytes(png)
            store.commit(CaptureKind.SCREENSHOT, f).also { changed() }
        } catch (_: java.io.IOException) {
            f.delete()
            false
        }
    }

    // ----- the system consent dialog -----

    private var consentCallback: ((Boolean) -> Unit)? = null
    private var projectionResult: Pair<Int, Intent>? = null

    internal fun askConsent(onResult: (Boolean) -> Unit) {
        val launch = consentLauncher
        if (launch == null) { onResult(false); return }
        consentCallback = onResult
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        try {
            launch(mpm.createScreenCaptureIntent())
        } catch (_: RuntimeException) {
            consentCallback = null
            onResult(false)
        }
    }

    /** The answer of the system dialog (the activity forwards it). The grant is used once, by the next recording, and kept nowhere else. */
    fun onConsentResult(resultCode: Int, data: Intent?) {
        val cb = consentCallback ?: return
        consentCallback = null
        if (resultCode == Activity.RESULT_OK && data != null) { projectionResult = resultCode to data; cb(true) } else cb(false)
    }

    /** The screen that launched the dialog is gone: the answer will never come. */
    fun consentLost() { consentCallback?.let { consentCallback = null; it(false) } }

    internal fun takeProjectionGrant(): Pair<Int, Intent>? = projectionResult.also { projectionResult = null }

    private companion object {
        const val DIR = "captures"
        const val TICK_MS = 250L
    }
}

/**
 * The MediaProjection recording (H.264, no audio, at most 1,280 px on the long side, 30 fps) in [RecordingService], a foreground service of type
 * `mediaProjection`. The system consent dialog is shown for every recording; Android 14 and later allows a grant to be used once.
 */
class AndroidScreenRecorder(private val context: Context, private val runtime: CaptureRuntime) : ScreenRecorder {
    private val main = Handler(Looper.getMainLooper())
    private var target: File? = null
    private var maxMs = 0L
    private var onEnded: ((Boolean) -> Unit)? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var media: MediaRecorder? = null
    private var running = false

    override fun requestConsent(onResult: (Boolean) -> Unit) { main.post { runtime.askConsent(onResult) } }

    override fun start(file: File, maxMs: Long, onEnded: (Boolean) -> Unit): Boolean {
        target = file
        this.maxMs = maxMs
        this.onEnded = onEnded
        runtime.permit.grant()
        return try {
            context.startForegroundService(Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_START))
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun stop() { main.post { finish(true) } }

    /** Called by the service once it is in the foreground and has taken the permit. False: nothing is recording. */
    fun begin(): Boolean {
        val file = target ?: return false
        val (code, data) = runtime.takeProjectionGrant() ?: return false
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        return try {
            val p = mpm.getMediaProjection(code, data) ?: return false
            p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { main.post { finish(true) } } }, main)
            projection = p
            val b = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val scale = Math.min(1.0, MAX_SIDE.toDouble() / Math.max(b.width(), b.height()))
            val w = even(b.width() * scale)
            val h = even(b.height() * scale)
            val r = MediaRecorder(context)
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            r.setVideoSize(w, h)
            r.setVideoFrameRate(FPS)
            r.setVideoEncodingBitRate(BITRATE)
            r.setMaxDuration(maxMs.toInt())
            r.setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) main.post { finish(true) } }
            r.setOutputFile(file.path)
            r.prepare()
            media = r
            display = p.createVirtualDisplay("updraft-recording", w, h, context.resources.displayMetrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, main)
            r.start()
            running = true
            true
        } catch (_: RuntimeException) {
            release()
            false
        } catch (_: java.io.IOException) {
            release()
            false
        }
    }

    private fun even(v: Double): Int = Math.max(2, (v.toInt() / 2) * 2)

    private fun finish(ok: Boolean) {
        val was = running
        var good = ok && was
        if (was) {
            try { media?.stop() } catch (_: RuntimeException) { good = false } // stopped too early: no frames, no file
        }
        running = false
        release()
        val cb = onEnded
        onEnded = null
        if (cb != null) cb(good)
        context.stopService(Intent(context, RecordingService::class.java))
    }

    private fun release() {
        try { display?.release() } catch (_: RuntimeException) { /* gone already */ }
        try { media?.release() } catch (_: RuntimeException) { /* gone already */ }
        try { projection?.stop() } catch (_: RuntimeException) { /* gone already */ }
        display = null; media = null; projection = null
    }

    /** The service is going away (the system, the process): whatever is open is let go and the recording counts as failed. */
    fun serviceGone() { if (running || onEnded != null) { running = false; finish(false) } }

    private companion object {
        const val MAX_SIDE = 1280
        const val FPS = 30
        const val BITRATE = 4_000_000
    }
}
