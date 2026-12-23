package dev.updraft.android

import android.accessibilityservice.AccessibilityService
import dev.updraft.android.data.AppScanner
import dev.updraft.android.data.DeviceCredential
import dev.updraft.android.data.SystemStatus
import dev.updraft.android.service.AndroidScreenshots
import dev.updraft.android.service.AndroidScreenState
import dev.updraft.android.service.AndroidUiWindows
import dev.updraft.android.service.androidActuators
import dev.updraft.android.service.displaySize
import dev.updraft.core.act.Actuators
import dev.updraft.core.act.FrameMask
import dev.updraft.core.act.ScreenshotSource
import dev.updraft.core.kill.GestureClock
import dev.updraft.core.screen.ScreenState
import dev.updraft.core.screen.UiWindows
import dev.updraft.core.voice.AudioSource
import dev.updraft.core.voice.EarconPlayer
import dev.updraft.core.voice.SpeechEngine
import dev.updraft.core.voice.TtsEngine

/**
 * Where the app touches the operating system, in one place, so that a test can replace exactly these and run everything else for real: the package
 * list and the launcher, the accessibility settings, the device credential, the node tree and the actuators of the service, the screenshots, the
 * recogniser, the speech output, the earcons and the microphone. Every member is null in the shipped app, which then uses the Android class.
 * Nothing here decides anything: a seam only reads or does what the platform would.
 */
internal class OsSeams(
    val scanner: AppScanner? = null,
    val launchers: (() -> Set<String>)? = null,
    val system: SystemStatus? = null,
    val credential: DeviceCredential? = null,
    val service: ServiceSeams? = null,
    val voice: VoiceSeams? = null,
)

/** What the service host reads and does through the OS. */
internal interface ServiceSeams {
    fun windows(service: AccessibilityService, secureProbe: (Int) -> Boolean): UiWindows
    fun screenState(service: AccessibilityService): ScreenState
    fun actuators(service: AccessibilityService, gestures: GestureClock): Actuators
    fun screenshots(service: AccessibilityService, hideInk: (Boolean) -> Unit, mask: (Int) -> FrameMask?): ScreenshotSource
}

/** What voice reads and does through the OS. A null member is the Android class. */
internal class VoiceSeams(
    val onDevice: SpeechEngine? = null,
    val network: SpeechEngine? = null,
    val tts: TtsEngine? = null,
    val earcons: EarconPlayer? = null,
    val source: AudioSource? = null,
)

internal object AndroidServiceSeams : ServiceSeams {
    override fun windows(service: AccessibilityService, secureProbe: (Int) -> Boolean): UiWindows =
        AndroidUiWindows(service, size = { displaySize(service) }, secureProbe = secureProbe)

    override fun screenState(service: AccessibilityService): ScreenState = AndroidScreenState(service)

    override fun actuators(service: AccessibilityService, gestures: GestureClock): Actuators = androidActuators(service, gestures)

    override fun screenshots(service: AccessibilityService, hideInk: (Boolean) -> Unit, mask: (Int) -> FrameMask?): ScreenshotSource =
        AndroidScreenshots(service, hideInk = hideInk, mask = mask)
}
