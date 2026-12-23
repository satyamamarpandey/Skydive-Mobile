package dev.updraft.android.service

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import dev.updraft.core.act.HandOffTarget
import dev.updraft.core.act.DeviceActions
import dev.updraft.core.act.DeviceResult
import dev.updraft.core.device.AudioStream
import dev.updraft.core.device.CallState
import dev.updraft.core.device.ClockCall
import dev.updraft.core.device.Day
import dev.updraft.core.device.HandOff
import dev.updraft.core.device.LaunchCall
import dev.updraft.core.device.PanelKind
import dev.updraft.core.device.SettingsPage
import dev.updraft.core.device.MediaKey
import dev.updraft.core.device.VolumeChange
import dev.updraft.core.device.VolumePlan
import java.util.Calendar

/**
 * The audio calls of [AndroidDeviceControls], one method per documented API call (docs/PHONE-COVERAGE-SPEC.md 5.3). Kept as a seam so a test can
 * record exactly which call was made with which arguments; [SystemAudio] is the only implementation that touches an `AudioManager`.
 */
interface AudioApi {
    fun isVolumeFixed(): Boolean
    fun volume(stream: Int): Int
    fun maxVolume(stream: Int): Int

    /** `AudioManager.adjustStreamVolume(stream, direction, flags)`. */
    fun adjust(stream: Int, direction: Int, flags: Int)

    /** `AudioManager.setStreamVolume(stream, index, flags)`. */
    fun set(stream: Int, index: Int, flags: Int)

    /** `AudioManager.dispatchMediaKeyEvent(event)`. */
    fun dispatchKey(event: KeyEvent)

    /** `AudioManager.getMode()`. */
    fun mode(): Int
}

/** The torch calls: `CameraManager.getCameraIdList`, `getCameraCharacteristics` and `setTorchMode`. */
interface TorchApi {
    /** The id of the first back camera that has a flash unit, or null. Needs no permission (basic characteristics). */
    fun flashCameraId(): String?

    fun setTorchMode(id: String, on: Boolean)
}

/** Who would handle an intent, and whether that is the system chooser. */
class ResolvedLaunch(val pkg: String, val chooser: Boolean = false)

/**
 * The two calls on the package manager and the activity launcher that a hand-off needs: [resolve] is `PackageManager.resolveActivity` with
 * `MATCH_DEFAULT_ONLY` (a reading), [start] is `startActivity` of exactly the intent that was resolved. Kept as a seam so a test records the intent.
 */
interface LaunchApi {
    fun resolve(intent: Intent): ResolvedLaunch?

    fun start(intent: Intent)
}

class SystemLaunch(private val context: Context) : LaunchApi {
    override fun resolve(intent: Intent): ResolvedLaunch? {
        val pm = context.packageManager
        val found = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        val info = found?.activityInfo ?: return null
        // With several handlers and no default Android answers with its own chooser (package `android`): the person picks, with a finger.
        return ResolvedLaunch(info.packageName, info.packageName == "android" || info.name.endsWith("ResolverActivity"))
    }

    override fun start(intent: Intent) = context.startActivity(intent)
}

/**
 * The intents of the hand-off catalogue and the clock rows (docs/PHONE-COVERAGE-SPEC.md 5.3), and the only place that builds one (invariant I10a). Each
 * row is one fixed template: a fixed action, a fixed scheme or type, and the validated fields of the call in a typed extra or an encoded query position.
 * The flags are `FLAG_ACTIVITY_NEW_TASK` and nothing else; there is no package, no component, no category, no `ClipData` and no URI grant. A row that
 * is not in the catalogue cannot be built: the `when`s are over sealed types.
 */
object HandOffIntents {
    fun build(call: LaunchCall, now: Calendar = Calendar.getInstance()): Intent = when (call) {
        is HandOff -> hand(call, now)
        is ClockCall -> clock(call)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** The documented "any" media focus, `vnd.android.cursor.item/` and an asterisk (written as an escape so the source scanners do not read it as a comment). */
    private const val ANY_FOCUS = "vnd.android.cursor.item/\u002a"

    private fun hand(h: HandOff, now: Calendar): Intent = when (h) {
        is HandOff.Dial -> Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", h.digits, null))
        is HandOff.MapPlace -> geo(h.query)
        is HandOff.Navigate -> geo(h.query)
        is HandOff.Search -> Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, h.query)
        is HandOff.Web -> Intent(Intent.ACTION_VIEW, Uri.Builder().scheme("https").authority(h.host).path("/").build())
        is HandOff.Play -> Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).putExtra(MediaStore.EXTRA_MEDIA_FOCUS, ANY_FOCUS).putExtra(SearchManager.QUERY, h.query)
        is HandOff.Camera -> Intent(if (h.video) MediaStore.INTENT_ACTION_VIDEO_CAMERA else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        HandOff.Alarms -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
        HandOff.Timers -> Intent(AlarmClock.ACTION_SHOW_TIMERS)
        is HandOff.Settings -> Intent(settingsAction(h.page))
        is HandOff.Panel -> Intent(panelAction(h.which))
        is HandOff.Sms -> Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", h.digits, null)).putExtra("sms_body", h.text)
        is HandOff.Email -> Intent(Intent.ACTION_SENDTO, Uri.Builder().scheme("mailto").encodedOpaquePart(h.address).build()).also { i -> h.subject?.let { i.putExtra(Intent.EXTRA_SUBJECT, it) } }
        is HandOff.Event -> Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE, h.title).also { i ->
            val w = h.at ?: return@also
            val begin = beginOf(w.day, w.hour, w.minute, now)
            i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            if (w.hour == null) i.putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
        }
        is HandOff.Contact -> Intent(Intent.ACTION_INSERT).setType(ContactsContract.Contacts.CONTENT_TYPE).putExtra(ContactsContract.Intents.Insert.NAME, h.name).also { i ->
            h.digits?.let { i.putExtra(ContactsContract.Intents.Insert.PHONE, it) }
        }
    }

    private fun geo(query: String): Intent = Intent(Intent.ACTION_VIEW, Uri.Builder().scheme("geo").encodedOpaquePart("0,0?q=" + Uri.encode(query)).build())

    private fun clock(c: ClockCall): Intent = when (c) {
        is ClockCall.Alarm -> Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, c.hour).putExtra(AlarmClock.EXTRA_MINUTES, c.minute).putExtra(AlarmClock.EXTRA_SKIP_UI, true).also { i ->
            c.label?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        }
        is ClockCall.Timer -> Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, c.seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, true).also { i ->
            c.label?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        }
        ClockCall.Dismiss -> Intent(AlarmClock.ACTION_DISMISS_ALARM).putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT)
        ClockCall.Snooze -> Intent(AlarmClock.ACTION_SNOOZE_ALARM)
    }

    private fun settingsAction(p: SettingsPage): String = when (p) {
        SettingsPage.WIFI -> Settings.ACTION_WIFI_SETTINGS
        SettingsPage.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
        SettingsPage.DISPLAY -> Settings.ACTION_DISPLAY_SETTINGS
        SettingsPage.SOUND -> Settings.ACTION_SOUND_SETTINGS
        SettingsPage.AIRPLANE -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
        SettingsPage.BATTERY -> Settings.ACTION_BATTERY_SAVER_SETTINGS
        SettingsPage.LOCATION -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
        SettingsPage.NETWORK -> Settings.ACTION_WIRELESS_SETTINGS
        SettingsPage.DATA -> Settings.ACTION_DATA_USAGE_SETTINGS
        SettingsPage.NFC -> Settings.ACTION_NFC_SETTINGS
        SettingsPage.DATE -> Settings.ACTION_DATE_SETTINGS
        SettingsPage.LANGUAGE -> Settings.ACTION_LOCALE_SETTINGS
        SettingsPage.STORAGE -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
        SettingsPage.NIGHTLIGHT -> Settings.ACTION_NIGHT_DISPLAY_SETTINGS
        SettingsPage.CAST -> Settings.ACTION_CAST_SETTINGS
        SettingsPage.DND -> Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS
    }

    private fun panelAction(k: PanelKind): String = when (k) {
        PanelKind.INTERNET -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
        PanelKind.WIFI -> Settings.Panel.ACTION_WIFI
        PanelKind.VOLUME -> Settings.Panel.ACTION_VOLUME
        PanelKind.NFC -> Settings.Panel.ACTION_NFC
    }

    /**
     * The start of an event as the phone's own calendar reads it: [day] (today when only a time was said), at [hour]:[minute], or midnight of that day for
     * an all-day event. A weekday is the next such day after today.
     */
    fun beginOf(day: Day?, hour: Int?, minute: Int?, now: Calendar): Long {
        val c = now.clone() as Calendar
        c.set(Calendar.HOUR_OF_DAY, hour ?: 0)
        c.set(Calendar.MINUTE, minute ?: 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        when (day) {
            null, Day.TODAY -> Unit
            Day.TOMORROW -> c.add(Calendar.DAY_OF_YEAR, 1)
            else -> {
                val want = when (day) {
                    Day.MONDAY -> Calendar.MONDAY; Day.TUESDAY -> Calendar.TUESDAY; Day.WEDNESDAY -> Calendar.WEDNESDAY; Day.THURSDAY -> Calendar.THURSDAY
                    Day.FRIDAY -> Calendar.FRIDAY; Day.SATURDAY -> Calendar.SATURDAY; else -> Calendar.SUNDAY
                }
                var ahead = (want - now.get(Calendar.DAY_OF_WEEK) + 7) % 7
                if (ahead == 0) ahead = 7
                c.add(Calendar.DAY_OF_YEAR, ahead)
            }
        }
        return c.timeInMillis
    }
}

class SystemAudio(private val audio: AudioManager) : AudioApi {
    override fun isVolumeFixed(): Boolean = audio.isVolumeFixed
    override fun volume(stream: Int): Int = audio.getStreamVolume(stream)
    override fun maxVolume(stream: Int): Int = audio.getStreamMaxVolume(stream)
    override fun adjust(stream: Int, direction: Int, flags: Int) = audio.adjustStreamVolume(stream, direction, flags)
    override fun set(stream: Int, index: Int, flags: Int) = audio.setStreamVolume(stream, index, flags)
    override fun dispatchKey(event: KeyEvent) = audio.dispatchMediaKeyEvent(event)
    override fun mode(): Int = audio.mode
}

class SystemTorch(private val cameras: CameraManager) : TorchApi {
    override fun flashCameraId(): String? = cameras.cameraIdList.firstOrNull { id ->
        val c = cameras.getCameraCharacteristics(id)
        c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true && c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
    }

    override fun setTorchMode(id: String, on: Boolean) = cameras.setTorchMode(id, on)
}

/**
 * The Android half of the device seam (docs/PHONE-COVERAGE-SPEC.md 5.3, phase C3): the sound and light rows of the catalogue, each one documented
 * call and nothing else. It is built in [androidActuators] only, and only `AccessibilityHands` calls it, after the gate and the token. It adds no
 * permission: the volume calls, the media key dispatch and the torch need none (no `CAMERA`: `setTorchMode` does not open the camera device).
 *
 *  - Music volume: `adjustStreamVolume(STREAM_MUSIC, ADJUST_RAISE | ADJUST_LOWER | ADJUST_MUTE | ADJUST_UNMUTE, FLAG_SHOW_UI)`, repeated for steps, and
 *    `setStreamVolume(STREAM_MUSIC, index, FLAG_SHOW_UI)` for a level.
 *  - Ring and alarm: always `setStreamVolume` with an index of at least 1 ([VolumePlan]), never `adjustStreamVolume(ADJUST_LOWER)`, which at the lowest
 *    step would switch the ringer to vibrate or silent and throw without Notification Policy Access.
 *  - Media keys: a down and an up `KeyEvent` through `dispatchMediaKeyEvent`.
 *  - Torch: `setTorchMode` on the first back camera with a flash unit.
 *
 * A `SecurityException` is "Android did not allow that"; a camera that is in use is "the camera is in use". Nothing else is said: Updraft cannot know
 * whether anything was playing, so a media key answers success without claiming an effect.
 */
class AndroidDeviceControls(
    private val audio: AudioApi,
    private val torch: TorchApi,
    private val launch: LaunchApi = object : LaunchApi {
        override fun resolve(intent: Intent): ResolvedLaunch? = null
        override fun start(intent: Intent) = throw ActivityNotFoundException()
    },
    private val calendar: () -> Calendar = { Calendar.getInstance() },
) : DeviceActions {
    constructor(context: Context) : this(
        SystemAudio(context.getSystemService(AudioManager::class.java)),
        SystemTorch(context.getSystemService(CameraManager::class.java)),
        SystemLaunch(context),
    )

    override fun volume(stream: AudioStream, change: VolumeChange): DeviceResult = guarded {
        if (audio.isVolumeFixed()) return@guarded DeviceResult.said("this device has a fixed volume")
        val type = streamType(stream)
        when (val plan = VolumePlan.of(stream, change, audio.volume(type), audio.maxVolume(type))) {
            is VolumePlan.Nothing -> DeviceResult.said(plan.say)
            is VolumePlan.SetIndex -> { audio.set(type, plan.index, AudioManager.FLAG_SHOW_UI); DeviceResult.done() }
            is VolumePlan.Adjust -> {
                val direction = when (plan.dir) {
                    VolumePlan.Adjust.Dir.RAISE -> AudioManager.ADJUST_RAISE
                    VolumePlan.Adjust.Dir.LOWER -> AudioManager.ADJUST_LOWER
                    VolumePlan.Adjust.Dir.MUTE -> AudioManager.ADJUST_MUTE
                    VolumePlan.Adjust.Dir.UNMUTE -> AudioManager.ADJUST_UNMUTE
                }
                repeat(plan.times) { audio.adjust(type, direction, AudioManager.FLAG_SHOW_UI) }
                DeviceResult.done()
            }
        }
    }

    override fun mediaKey(key: MediaKey): DeviceResult = guarded {
        val code = when (key) {
            MediaKey.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaKey.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaKey.TOGGLE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MediaKey.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaKey.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            MediaKey.STOP -> KeyEvent.KEYCODE_MEDIA_STOP
        }
        audio.dispatchKey(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchKey(KeyEvent(KeyEvent.ACTION_UP, code))
        DeviceResult.done()
    }

    override fun torch(on: Boolean): DeviceResult = guarded {
        val id = torch.flashCameraId() ?: return@guarded DeviceResult.said("this phone has no flashlight")
        torch.setTorchMode(id, on)
        DeviceResult.done()
    }

    /** Who would handle the call's fixed intent now. A reading: nothing starts. Null when no app can (or the package manager would not say). */
    override fun resolve(call: LaunchCall): HandOffTarget? = try {
        launch.resolve(HandOffIntents.build(call, calendar()))?.let { HandOffTarget(it.pkg, it.chooser) }
    } catch (_: RuntimeException) {
        null
    }

    /**
     * `startActivity` of the call's fixed intent, and only if it still resolves to [expected] (the package the gate judged). A phone that blocks the
     * start answers plainly and nothing is retried through another route (spec 5.3 rule 7).
     */
    override fun start(call: LaunchCall, expected: HandOffTarget): DeviceResult {
        val intent = HandOffIntents.build(call, calendar())
        return try {
            val now = launch.resolve(intent) ?: return DeviceResult.said("no app on this phone can do that")
            if (now.pkg != expected.pkg || now.chooser != expected.chooser) return DeviceResult.said("the screen changed")
            launch.start(intent)
            DeviceResult.done()
        } catch (_: ActivityNotFoundException) {
            DeviceResult.said("no app on this phone can do that")
        } catch (_: SecurityException) {
            DeviceResult.said("Android did not let me open that")
        } catch (_: RuntimeException) {
            DeviceResult.said("Android did not let me open that")
        }
    }

    /** The audio mode and nothing else: never the call log or a number (C-10). */
    override fun callState(): CallState = when (try { audio.mode() } catch (_: RuntimeException) { AudioManager.MODE_NORMAL }) {
        AudioManager.MODE_RINGTONE -> CallState.RINGING
        AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION -> CallState.IN_CALL
        else -> CallState.NONE
    }

    private fun streamType(s: AudioStream): Int = when (s) {
        AudioStream.MUSIC -> AudioManager.STREAM_MUSIC
        AudioStream.RING -> AudioManager.STREAM_RING
        AudioStream.ALARM -> AudioManager.STREAM_ALARM
    }

    private inline fun guarded(block: () -> DeviceResult): DeviceResult = try {
        block()
    } catch (_: SecurityException) {
        DeviceResult.said("Android did not allow that")
    } catch (_: CameraAccessException) {
        DeviceResult.said("the camera is in use")
    } catch (_: IllegalArgumentException) {
        DeviceResult.said("this phone did not accept that")
    }
}
