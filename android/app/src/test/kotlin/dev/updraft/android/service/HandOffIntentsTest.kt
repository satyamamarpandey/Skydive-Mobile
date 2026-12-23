package dev.updraft.android.service

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import dev.updraft.core.act.HandOffTarget
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.parseLine
import dev.updraft.core.commands.quote
import dev.updraft.core.device.ClockCall
import dev.updraft.core.device.Day
import dev.updraft.core.device.EventWhen
import dev.updraft.core.device.HandOff
import dev.updraft.core.device.LaunchCall
import dev.updraft.core.device.PanelKind
import dev.updraft.core.device.SettingsPage
import java.util.Calendar
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The hand-off and clock rows of `AndroidDeviceControls` (docs/PHONE-COVERAGE-SPEC.md 5.3, phases C4b and C4c): each catalogue row makes exactly its
 * template intent, with the documented action, data, type and extras, and `FLAG_ACTIVITY_NEW_TASK` and nothing else.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 37])
class HandOffIntentsTest {
    private class FakeLaunch(var handler: ResolvedLaunch? = ResolvedLaunch("com.example.handler")) : LaunchApi {
        val started = ArrayList<Intent>()
        val resolved = ArrayList<Intent>()
        var throws: RuntimeException? = null
        override fun resolve(intent: Intent): ResolvedLaunch? { resolved.add(intent); return handler }
        override fun start(intent: Intent) { throws?.let { throw it }; started.add(intent) }
    }

    private val noon = Calendar.getInstance().also { it.clear(); it.set(2026, Calendar.DECEMBER, 23, 12, 0, 0) } // a Wednesday

    private fun build(c: LaunchCall): Intent = HandOffIntents.build(c, noon)

    private fun Intent.extrasMap(): Map<String, Any?> = extras?.keySet()?.associateWith { @Suppress("DEPRECATION") extras!!.get(it) } ?: emptyMap()

    private fun assertTemplate(c: LaunchCall, action: String, data: String? = null, type: String? = null, extras: Map<String, Any?> = emptyMap()) {
        val i = build(c)
        assertEquals(c.line, action, i.action)
        assertEquals(c.line, data, i.dataString)
        assertEquals(c.line, type, i.type)
        assertEquals(c.line, extras, i.extrasMap())
        assertEquals(c.line, Intent.FLAG_ACTIVITY_NEW_TASK, i.flags)
        assertNull(c.line, i.`package`)
        assertNull(c.line, i.component)
        assertNull(c.line, i.categories)
        assertNull(c.line, i.clipData)
        assertNull(c.line, i.selector)
    }

    @Test fun eachRowOfTheCatalogueIsExactlyItsTemplate() {
        assertTemplate(HandOff.Dial("555 0100"), Intent.ACTION_DIAL, "tel:555%200100")
        assertTemplate(HandOff.Dial("+44 20 7946 0000"), Intent.ACTION_DIAL, "tel:%2B44%2020%207946%200000")
        assertTemplate(HandOff.MapPlace("central station"), Intent.ACTION_VIEW, "geo:0,0?q=central%20station")
        assertTemplate(HandOff.Navigate("12 elm street & 5th"), Intent.ACTION_VIEW, "geo:0,0?q=12%20elm%20street%20%26%205th")
        assertTemplate(HandOff.Search("trail shoes"), Intent.ACTION_WEB_SEARCH, extras = mapOf(SearchManager.QUERY to "trail shoes"))
        assertTemplate(HandOff.Web("example.org"), Intent.ACTION_VIEW, "https://example.org/")
        assertTemplate(HandOff.Play("blue hour"), MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH, extras = mapOf(MediaStore.EXTRA_MEDIA_FOCUS to "vnd.android.cursor.item/*", SearchManager.QUERY to "blue hour"))
        assertTemplate(HandOff.Camera(false), MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        assertTemplate(HandOff.Camera(true), MediaStore.INTENT_ACTION_VIDEO_CAMERA)
        assertTemplate(HandOff.Alarms, AlarmClock.ACTION_SHOW_ALARMS)
        assertTemplate(HandOff.Timers, AlarmClock.ACTION_SHOW_TIMERS)
        assertTemplate(HandOff.Sms("555 0100", "running late"), Intent.ACTION_SENDTO, "smsto:555%200100", extras = mapOf("sms_body" to "running late"))
        assertTemplate(HandOff.Email("pat@example.org", "lunch"), Intent.ACTION_SENDTO, "mailto:pat@example.org", extras = mapOf(Intent.EXTRA_SUBJECT to "lunch"))
        assertTemplate(HandOff.Email("pat@example.org", null), Intent.ACTION_SENDTO, "mailto:pat@example.org")
        assertTemplate(HandOff.Event("dentist", null), Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI.toString(), extras = mapOf(CalendarContract.Events.TITLE to "dentist"))
        assertTemplate(HandOff.Contact("Sam", "555 0100"), Intent.ACTION_INSERT, type = ContactsContract.Contacts.CONTENT_TYPE, extras = mapOf(ContactsContract.Intents.Insert.NAME to "Sam", ContactsContract.Intents.Insert.PHONE to "555 0100"))
        assertTemplate(HandOff.Contact("Sam", null), Intent.ACTION_INSERT, type = ContactsContract.Contacts.CONTENT_TYPE, extras = mapOf(ContactsContract.Intents.Insert.NAME to "Sam"))
    }

    @Test fun theSettingsPagesAndPanelsAreTheirOwnDocumentedActionsAndNothingElse() {
        val pages = mapOf(
            SettingsPage.WIFI to Settings.ACTION_WIFI_SETTINGS, SettingsPage.BLUETOOTH to Settings.ACTION_BLUETOOTH_SETTINGS, SettingsPage.DISPLAY to Settings.ACTION_DISPLAY_SETTINGS,
            SettingsPage.SOUND to Settings.ACTION_SOUND_SETTINGS, SettingsPage.AIRPLANE to Settings.ACTION_AIRPLANE_MODE_SETTINGS, SettingsPage.BATTERY to Settings.ACTION_BATTERY_SAVER_SETTINGS,
            SettingsPage.LOCATION to Settings.ACTION_LOCATION_SOURCE_SETTINGS, SettingsPage.NETWORK to Settings.ACTION_WIRELESS_SETTINGS, SettingsPage.DATA to Settings.ACTION_DATA_USAGE_SETTINGS,
            SettingsPage.NFC to Settings.ACTION_NFC_SETTINGS, SettingsPage.DATE to Settings.ACTION_DATE_SETTINGS, SettingsPage.LANGUAGE to Settings.ACTION_LOCALE_SETTINGS,
            SettingsPage.STORAGE to Settings.ACTION_INTERNAL_STORAGE_SETTINGS, SettingsPage.NIGHTLIGHT to Settings.ACTION_NIGHT_DISPLAY_SETTINGS, SettingsPage.CAST to Settings.ACTION_CAST_SETTINGS,
            SettingsPage.DND to Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS,
        )
        assertEquals(SettingsPage.entries.toSet(), pages.keys)
        for ((p, a) in pages) assertTemplate(HandOff.Settings(p), a)
        assertEquals(pages.values.toSet().size, pages.size)
        assertTemplate(HandOff.Panel(PanelKind.INTERNET), Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
        assertTemplate(HandOff.Panel(PanelKind.WIFI), Settings.Panel.ACTION_WIFI)
        assertTemplate(HandOff.Panel(PanelKind.VOLUME), Settings.Panel.ACTION_VOLUME)
        assertTemplate(HandOff.Panel(PanelKind.NFC), Settings.Panel.ACTION_NFC)
        // none of the pages the spec never offers is one of them
        val never = listOf(Settings.ACTION_SETTINGS, Settings.ACTION_APPLICATION_SETTINGS, Settings.ACTION_SECURITY_SETTINGS, Settings.ACTION_PRIVACY_SETTINGS, Settings.ACTION_ACCESSIBILITY_SETTINGS, Settings.ACTION_HOME_SETTINGS, Settings.ACTION_INPUT_METHOD_SETTINGS)
        assertTrue(pages.values.none { it in never })
    }

    @Test fun theClockRowsAreTheAlarmClockIntentsWithTheDocumentedExtras() {
        assertTemplate(ClockCall.Alarm(7, 30, null), AlarmClock.ACTION_SET_ALARM, extras = mapOf(AlarmClock.EXTRA_HOUR to 7, AlarmClock.EXTRA_MINUTES to 30, AlarmClock.EXTRA_SKIP_UI to true))
        assertTemplate(ClockCall.Alarm(19, 5, "gym"), AlarmClock.ACTION_SET_ALARM, extras = mapOf(AlarmClock.EXTRA_HOUR to 19, AlarmClock.EXTRA_MINUTES to 5, AlarmClock.EXTRA_SKIP_UI to true, AlarmClock.EXTRA_MESSAGE to "gym"))
        assertTemplate(ClockCall.Timer(600, null), AlarmClock.ACTION_SET_TIMER, extras = mapOf(AlarmClock.EXTRA_LENGTH to 600, AlarmClock.EXTRA_SKIP_UI to true))
        assertTemplate(ClockCall.Timer(86_400, "tea"), AlarmClock.ACTION_SET_TIMER, extras = mapOf(AlarmClock.EXTRA_LENGTH to 86_400, AlarmClock.EXTRA_SKIP_UI to true, AlarmClock.EXTRA_MESSAGE to "tea"))
        assertTemplate(ClockCall.Dismiss, AlarmClock.ACTION_DISMISS_ALARM, extras = mapOf(AlarmClock.EXTRA_ALARM_SEARCH_MODE to AlarmClock.ALARM_SEARCH_MODE_NEXT))
        assertTemplate(ClockCall.Snooze, AlarmClock.ACTION_SNOOZE_ALARM)
        // the length stays inside what the documentation allows, whatever the matcher said
        for (s in listOf(1, 60, 86_400)) assertTrue(build(ClockCall.Timer(s, null)).getIntExtra(AlarmClock.EXTRA_LENGTH, -1) in 1..86_400)
    }

    @Test fun anEventStartsWhereThePhonesCalendarSaysItDoes() {
        fun begin(w: EventWhen) = build(HandOff.Event("x", w)).getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1)
        fun at(y: Int, m: Int, d: Int, h: Int, min: Int) = Calendar.getInstance().also { it.clear(); it.set(y, m, d, h, min, 0) }.timeInMillis
        assertEquals(at(2026, Calendar.DECEMBER, 24, 15, 0), begin(EventWhen(Day.TOMORROW, 15, 0)))
        assertEquals(at(2026, Calendar.DECEMBER, 23, 9, 5), begin(EventWhen(Day.TODAY, 9, 5)))
        assertEquals(at(2026, Calendar.DECEMBER, 23, 17, 30), begin(EventWhen(null, 17, 30)))
        assertEquals(at(2026, Calendar.DECEMBER, 25, 9, 0), begin(EventWhen(Day.FRIDAY, 9, 0)))
        assertEquals("the same weekday is the next one, not today", at(2026, Calendar.DECEMBER, 30, 8, 0), begin(EventWhen(Day.WEDNESDAY, 8, 0)))
        assertEquals(at(2026, Calendar.DECEMBER, 27, 8, 0), begin(EventWhen(Day.SUNDAY, 8, 0)))
        val allDay = build(HandOff.Event("trip", EventWhen(Day.FRIDAY, null, null)))
        assertEquals(at(2026, Calendar.DECEMBER, 25, 0, 0), allDay.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1))
        assertTrue(allDay.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false))
        assertFalse(build(HandOff.Event("x", EventWhen(Day.TOMORROW, 15, 0))).hasExtra(CalendarContract.EXTRA_EVENT_ALL_DAY))
    }

    // ---- resolve and start ----

    @Test fun startOpensTheIntentOnlyForThePackageTheGateJudged() {
        val l = FakeLaunch()
        val c = AndroidDeviceControls(FakeAudioForIntents(), FakeTorchForIntents(), l) { noon }
        val call = HandOff.Dial("555 0100")
        val target = c.resolve(call)!!
        assertEquals(HandOffTarget("com.example.handler", false), target)
        assertTrue(c.start(call, target).ok)
        assertEquals(1, l.started.size)
        assertEquals("tel:555%200100", l.started.single().dataString)
        // a different handler now: nothing starts
        l.handler = ResolvedLaunch("com.example.other")
        val r = c.start(call, target)
        assertFalse(r.ok)
        assertEquals(1, l.started.size)
        // the system chooser is its own answer
        l.handler = ResolvedLaunch("android", chooser = true)
        assertTrue(c.resolve(call)!!.chooser)
        assertFalse("a package that became a chooser is not the one judged", c.start(call, target).ok)
        assertTrue(c.start(call, HandOffTarget("android", true)).ok)
    }

    @Test fun noHandlerAndAPhoneThatBlocksTheStartAreAnsweredPlainlyAndNeverRetried() {
        val l = FakeLaunch(handler = null)
        val c = AndroidDeviceControls(FakeAudioForIntents(), FakeTorchForIntents(), l) { noon }
        assertNull(c.resolve(HandOff.Alarms))
        assertEquals("no app on this phone can do that", c.start(HandOff.Alarms, HandOffTarget("x")).text)
        assertTrue(l.started.isEmpty())
        l.handler = ResolvedLaunch("com.example.handler")
        for (e in listOf<RuntimeException>(ActivityNotFoundException(), SecurityException("no"), IllegalStateException("background"))) {
            l.throws = e
            val r = c.start(HandOff.Alarms, HandOffTarget("com.example.handler"))
            assertFalse(r.ok)
            assertTrue(r.text, r.text == "no app on this phone can do that" || r.text == "Android did not let me open that")
        }
        assertTrue("one attempt each, nothing else started", l.started.isEmpty())
    }

    @Suppress("DEPRECATION")
    @Test fun theSystemLaunchReadsTheDefaultHandlerAndKnowsTheChooser() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sp = shadowOf(ctx.packageManager)
        val call = HandOff.Dial("555 0100")
        val intent = HandOffIntents.build(call)
        val ri = ResolveInfo().also { it.activityInfo = ActivityInfo().also { a -> a.packageName = "com.example.dialer"; a.name = "com.example.dialer.Main" } }
        sp.addResolveInfoForIntent(intent, ri)
        assertEquals("com.example.dialer", SystemLaunch(ctx).resolve(intent)?.pkg)
        assertFalse(SystemLaunch(ctx).resolve(intent)!!.chooser)
        val chooser = ResolveInfo().also { it.activityInfo = ActivityInfo().also { a -> a.packageName = "android"; a.name = "com.android.internal.app.ResolverActivity" } }
        val other = HandOffIntents.build(HandOff.Search("x"))
        sp.addResolveInfoForIntent(other, chooser)
        assertTrue(SystemLaunch(ctx).resolve(other)!!.chooser)
        assertNull(SystemLaunch(ctx).resolve(HandOffIntents.build(HandOff.Camera(true))))
    }

    // ---- 5,000 random slot strings never make anything but the template ----

    @Test fun fiveThousandRandomSlotStringsNeverMakeAnIntentThatIsNotTheTemplate() {
        val rnd = Random(77)
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCXYZ0123456789 .-_+*#@:/\\\"'?&=%;\n\t\u0000\u200b\u202e\u00e9\u4f8b\u0430xn--"
        fun junk(): String = when (rnd.nextInt(7)) {
            0 -> ""
            1 -> "https://evil.example/" + rnd.nextInt(100)
            2 -> "tel:555;intent://x#Intent;scheme=http;end"
            3 -> "*#06#"
            4 -> "content://com.android.contacts/contacts"
            else -> (0 until 1 + rnd.nextInt(40)).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
        }
        val verbs = listOf("dial", "map", "navigate", "search", "play", "web", "sms", "email", "event", "contact", "alarm", "timer")
        val allowedActions = setOf(
            Intent.ACTION_DIAL, Intent.ACTION_VIEW, Intent.ACTION_WEB_SEARCH, MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH, Intent.ACTION_SENDTO, Intent.ACTION_INSERT,
            AlarmClock.ACTION_SET_ALARM, AlarmClock.ACTION_SET_TIMER,
        )
        val allowedExtras = setOf(
            SearchManager.QUERY, MediaStore.EXTRA_MEDIA_FOCUS, "sms_body", Intent.EXTRA_SUBJECT, CalendarContract.Events.TITLE, CalendarContract.EXTRA_EVENT_BEGIN_TIME,
            CalendarContract.EXTRA_EVENT_ALL_DAY, ContactsContract.Intents.Insert.NAME, ContactsContract.Intents.Insert.PHONE, AlarmClock.EXTRA_HOUR, AlarmClock.EXTRA_MINUTES,
            AlarmClock.EXTRA_SKIP_UI, AlarmClock.EXTRA_MESSAGE, AlarmClock.EXTRA_LENGTH,
        )
        var made = 0
        repeat(5000) {
            val v = verbs[rnd.nextInt(verbs.size)]
            val args = (0 until 1 + rnd.nextInt(3)).joinToString(" ") { quote(junk()) }
            val c = ((parseLine("device $v $args", ParseOptions(native = true)) as? Command)?.args?.device as? LaunchCall) ?: return@repeat
            made++
            val i = HandOffIntents.build(c, noon)
            assertTrue("${c.line}: ${i.action}", i.action in allowedActions)
            assertEquals(c.line, Intent.FLAG_ACTIVITY_NEW_TASK, i.flags)
            assertNull(c.line, i.`package`); assertNull(c.line, i.component); assertNull(c.line, i.categories); assertNull(c.line, i.clipData); assertNull(c.line, i.selector)
            assertTrue(c.line + " " + i.extrasMap().keys, i.extrasMap().keys.all { it in allowedExtras })
            val scheme = i.data?.scheme
            when (c) {
                is HandOff.Dial -> assertEquals("tel", scheme)
                is HandOff.Sms -> assertEquals("smsto", scheme)
                is HandOff.Email -> assertEquals("mailto", scheme)
                is HandOff.MapPlace, is HandOff.Navigate -> { assertEquals("geo", scheme); assertTrue(i.dataString!!.startsWith("geo:0,0?q=")) }
                is HandOff.Web -> {
                    assertEquals("https", scheme)
                    assertEquals(c.host, i.data!!.host)
                    assertEquals("/", i.data!!.path)
                    assertEquals(-1, i.data!!.port)
                    assertNull(i.data!!.userInfo); assertNull(i.data!!.query); assertNull(i.data!!.fragment)
                }
                is HandOff.Event -> assertEquals(CalendarContract.Events.CONTENT_URI, i.data)
                else -> assertNull(c.line, scheme)
            }
            // a text is only ever a typed extra or a percent-encoded query: it is never a different scheme
            if (c is HandOff.MapPlace) assertEquals(c.query, android.net.Uri.decode(i.dataString!!.substringAfter("geo:0,0?q=")))
            if (c is HandOff.Dial) assertEquals("tel", android.net.Uri.parse(i.dataString).scheme)
        }
        assertTrue("the fuzz really made intents: $made", made > 150)
        assertNotNull(allowedActions)
    }
}

// the two seams the intent tests do not use, as no-ops
private class FakeAudioForIntents : AudioApi {
    override fun isVolumeFixed() = false
    override fun volume(stream: Int) = 0
    override fun maxVolume(stream: Int) = 0
    override fun adjust(stream: Int, direction: Int, flags: Int) = Unit
    override fun set(stream: Int, index: Int, flags: Int) = Unit
    override fun dispatchKey(event: android.view.KeyEvent) = Unit
    override fun mode() = 0
}

private class FakeTorchForIntents : TorchApi {
    override fun flashCameraId(): String? = null
    override fun setTorchMode(id: String, on: Boolean) = Unit
}
