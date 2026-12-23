package dev.updraft.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.lifecycleScope
import dev.updraft.android.data.ActivitySystemActions
import dev.updraft.android.model.AppController
import dev.updraft.android.model.Env
import dev.updraft.android.ui.IconLoader
import dev.updraft.android.ui.LocalIconLoader
import dev.updraft.android.ui.UpdraftApp

/**
 * The shell. The intent that started it is never read: it carries no task, no setting, no permission and no URL (D7, spec 3.3: no
 * deep link, no custom scheme). What the screens show is state of [AppController] and nothing else.
 */
class MainActivity : ComponentActivity() {
    private lateinit var controller: AppController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as? UpdraftApplication
        val env: Env = app?.container?.also { it.actions = ActivitySystemActions(this); it.hostActivity = java.lang.ref.WeakReference(this) }?.env() ?: error("the application class is not UpdraftApplication")
        // The system's screen-recording dialog (A12): started only by a record button of Updraft's own screen, answered here, used once.
        val consent = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
            app.container.capture.onConsentResult(r.resultCode, r.data)
        }
        app.container.capture.consentLauncher = { consent.launch(it) }
        // Export and import of a workflow (A13): the system's document pickers, opened only by a button of Updraft's own screen, answered here, used once.
        val picker = app.container.workflowPicker
        val exportDoc = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { picker.onExportUri(it) }
        val importDoc = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { picker.onImportUri(it) }
        picker.exportLauncher = { exportDoc.launch(it) }
        picker.importLauncher = { importDoc.launch(arrayOf("*/*")) }
        controller = AppController(env, lifecycleScope)
        controller.scan(silent = true)
        val icons = IconLoader { pkg ->
            try { packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() } catch (_: android.content.pm.PackageManager.NameNotFoundException) { null }
        }
        setContent {
            CompositionLocalProvider(LocalIconLoader provides icons) { UpdraftApp(controller) }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != ActivitySystemActions.REQUEST_MICROPHONE) return
        val i = permissions.indexOf(android.Manifest.permission.RECORD_AUDIO)
        controller.onMicrophoneResult(i >= 0 && grantResults.getOrNull(i) == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }

    override fun onDestroy() {
        (application as? UpdraftApplication)?.container?.hostActivity = null
        (application as? UpdraftApplication)?.container?.workflowPicker?.let { it.exportLauncher = null; it.importLauncher = null }
        (application as? UpdraftApplication)?.container?.capture?.let { it.consentLauncher = null; it.consentLost() }
        controller.close()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        controller.onResume()
    }

    override fun onStop() {
        controller.onStop()
        super.onStop()
    }

    /**
     * A touch that reached this window through another app's window is dropped (tapjacking). Every switch that widens what Updraft may do, and every
     * start by touch (Run of a workflow, Talk live, Record, Download), is a touch in this activity: it counts only when the person could see what they
     * touched. The pills of the overlay drop the same touches (6.4 rule 3).
     */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (dev.updraft.android.overlay.TouchAdapter.coveredByAnotherWindow(ev)) return true
        return super.dispatchTouchEvent(ev)
    }
}
