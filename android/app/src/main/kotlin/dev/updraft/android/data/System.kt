package dev.updraft.android.data

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.CancellationSignal
import android.provider.Settings
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * The device credential (screen lock, fingerprint or face) as a yes or no. Asked before a sensitive app is enabled, before a
 * hands-free session and before the optional key lock (spec 6.2, 7.4). Fails closed: no credential set, or any error, is "no".
 */
interface DeviceCredential {
    suspend fun verify(reason: String): Boolean
}

/** The framework prompt (`android.hardware.biometrics.BiometricPrompt`); `androidx.biometric` is not on the dependency list. */
class FrameworkCredential(private val context: Context) : DeviceCredential {
    private val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    override suspend fun verify(reason: String): Boolean {
        val manager = context.getSystemService(BiometricManager::class.java) ?: return false
        if (manager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) return false
        return suspendCancellableCoroutine { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            val prompt = BiometricPrompt.Builder(context).setTitle(reason).setAllowedAuthenticators(authenticators).build()
            prompt.authenticate(
                signal, context.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
            )
        }
    }
}

/** What the app reads from the OS about itself. Nothing here changes anything. */
interface SystemStatus {
    fun accessibilityEnabled(): Boolean
    fun microphoneGranted(): Boolean
    val sdkInt: Int
    val deviceModel: String
}

class AndroidSystemStatus(private val context: Context) : SystemStatus {
    override fun accessibilityEnabled(): Boolean {
        val raw = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val mine = ComponentName(context.packageName, "dev.updraft.android.UpdraftAccessibilityService")
        return raw.split(':').any { ComponentName.unflattenFromString(it) == mine }
    }

    override fun microphoneGranted(): Boolean = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override val sdkInt: Int get() = android.os.Build.VERSION.SDK_INT
    override val deviceModel: String get() = android.os.Build.MODEL.orEmpty()
}

/** The two system screens the app opens, and only on a tap of the person. Never from a run, a link or a model. */
interface SystemActions {
    fun openAccessibilitySettings()
    fun openAppInfo()

    /** The system's question for the microphone (and the notification permission of the microphone service). Only on a tap of the person. */
    fun requestMicrophone() = Unit
}

class ActivitySystemActions(private val activity: Activity) : SystemActions {
    override fun openAccessibilitySettings() {
        activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    override fun openAppInfo() {
        activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)))
    }

    override fun requestMicrophone() {
        // The notification permission exists from API 33; below that the microphone service's notification needs none.
        val wanted = if (android.os.Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS) else arrayOf(Manifest.permission.RECORD_AUDIO)
        activity.requestPermissions(wanted, REQUEST_MICROPHONE)
    }

    companion object {
        const val REQUEST_MICROPHONE = 41
    }
}
