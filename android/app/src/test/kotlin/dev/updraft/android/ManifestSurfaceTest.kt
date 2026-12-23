package dev.updraft.android

import dev.updraft.android.ManifestSupport.attr
import dev.updraft.android.ManifestSupport.children
import dev.updraft.android.ManifestSupport.elements
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * docs/NATIVE-APPS-SPEC.md 3.3: the merged manifest of the variant under test is compared with the list in the spec.
 * A permission, an exported component or a provider that appears (from this app or from a library) fails here.
 */
class ManifestSurfaceTest {
    private val doc = ManifestSupport.merged()

    private val specPermissions = setOf(
        "android.permission.INTERNET",
        "android.permission.RECORD_AUDIO",
        "android.permission.FOREGROUND_SERVICE",
        "android.permission.FOREGROUND_SERVICE_MICROPHONE",
        "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.USE_BIOMETRIC",
        "android.permission.VIBRATE",
        // phase C4 (docs/PHONE-COVERAGE-SPEC.md C-8): the one permission of the clock intents; a normal permission, no prompt
        "com.android.alarm.permission.SET_ALARM",
    )

    @Test
    fun permissionsAreExactlyTheListOfSpec33() {
        val declared = doc.elements("uses-permission").mapNotNull { it.attr("name") }
        assertEquals("a permission was added or removed (also check library manifests): $declared", specPermissions, declared.toSet())
        assertEquals("a permission is requested twice", declared.size, declared.toSet().size)
        assertTrue("no permission may be declared with uses-permission-sdk-23", doc.elements("uses-permission-sdk-23").isEmpty())
    }

    @Test
    fun theDeniedPermissionsAreAbsent() {
        val denied = listOf(
            "SYSTEM_ALERT_WINDOW", "QUERY_ALL_PACKAGES", "RECEIVE_BOOT_COMPLETED", "BLUETOOTH", "BLUETOOTH_CONNECT", "BLUETOOTH_SCAN",
            "READ_CONTACTS", "WRITE_CONTACTS", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE",
            "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "READ_PHONE_STATE", "CALL_PHONE", "READ_SMS", "SEND_SMS",
            "READ_CALL_LOG", "CAMERA", "BIND_DEVICE_ADMIN", "REQUEST_INSTALL_PACKAGES", "WAKE_LOCK", "ACCESS_NETWORK_STATE",
        ).map { "android.permission.$it" }
        val declared = doc.elements("uses-permission").mapNotNull { it.attr("name") }.toSet()
        denied.forEach { assertFalse("$it must not be declared", it in declared) }
    }

    @Test
    fun onlyTheThreeComponentsOfSpec33AreExported() {
        val components = listOf("activity", "activity-alias", "service", "receiver", "provider").flatMap { doc.elements(it) }
        val exported = components.filter { it.attr("exported") == "true" }.map { it.attr("name") }.toSet()
        assertEquals(
            setOf("dev.updraft.android.MainActivity", "dev.updraft.android.UpdraftAccessibilityService", "dev.updraft.android.UpdraftTileService"),
            exported,
        )
        assertTrue("every component states exported explicitly", components.all { it.attr("exported") != null })
    }

    @Test
    fun theServicesAreProtectedByTheirSystemPermissions() {
        val services = doc.elements("service").associateBy { it.attr("name") }
        assertEquals(
            setOf("dev.updraft.android.UpdraftAccessibilityService", "dev.updraft.android.UpdraftTileService", "dev.updraft.android.VoiceService", "dev.updraft.android.RecordingService") + GoogleManifest.services,
            services.keys,
        )
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", services.getValue("dev.updraft.android.UpdraftAccessibilityService").attr("permission"))
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", services.getValue("dev.updraft.android.UpdraftTileService").attr("permission"))
    }

    @Test
    fun theVoiceServiceIsNotExportedIsOfTypeMicrophoneAndHasNoIntentFilter() {
        val v = doc.elements("service").single { it.attr("name") == "dev.updraft.android.VoiceService" }
        assertEquals("false", v.attr("exported"))
        assertEquals("microphone", v.attr("foregroundServiceType"))
        assertTrue("no intent filter: nothing can address it by action", v.children("intent-filter").isEmpty())
        assertEquals(
            "only the two foreground services of spec 3.3: microphone and mediaProjection",
            mapOf("dev.updraft.android.VoiceService" to "microphone", "dev.updraft.android.RecordingService" to "mediaProjection"),
            doc.elements("service").filter { it.attr("foregroundServiceType") != null }.associate { it.attr("name")!! to it.attr("foregroundServiceType")!! },
        )
    }

    @Test
    fun theRecordingServiceIsNotExportedIsOfTypeMediaProjectionAndHasNoIntentFilter() {
        val r = doc.elements("service").single { it.attr("name") == "dev.updraft.android.RecordingService" }
        assertEquals("false", r.attr("exported"))
        assertEquals("mediaProjection", r.attr("foregroundServiceType"))
        assertTrue("no intent filter: nothing can address it by action", r.children("intent-filter").isEmpty())
        assertTrue("FOREGROUND_SERVICE_MEDIA_PROJECTION is on the list of spec 3.3", "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" in specPermissions)
    }

    @Test
    fun theOnlyProviderIsTheNonExportedFileProviderForCapturesThePersonMade() {
        val providers = doc.elements("provider")
        assertEquals(1, providers.size)
        val p = providers.single()
        assertEquals("androidx.core.content.FileProvider", p.attr("name"))
        assertEquals("false", p.attr("exported"))
        assertEquals("true", p.attr("grantUriPermissions"))
        assertTrue(p.attr("authorities")!!.endsWith(".captures"))
        assertTrue("androidx.startup is still removed", doc.elements("provider").none { it.attr("name") == "androidx.startup.InitializationProvider" })
    }

    @Test
    fun noProviderNoReceiverNoDeepLink() {
        assertEquals("no content provider but the FileProvider of A12", listOf("androidx.core.content.FileProvider"), doc.elements("provider").map { it.attr("name") })
        assertTrue("no broadcast receiver", doc.elements("receiver").isEmpty())
        assertTrue("no deep link, no custom scheme, no app link: an intent filter has no <data>", doc.elements("intent-filter").all { it.children("data").isEmpty() })
        val actions = doc.elements("intent-filter").flatMap { it.children("action") }.mapNotNull { it.attr("name") }.toSet()
        assertEquals(
            setOf("android.intent.action.MAIN", "android.accessibilityservice.AccessibilityService", "android.service.quicksettings.action.QS_TILE"),
            actions,
        )
    }

    @Test
    fun applicationFlagsAreStrict() {
        val app = doc.elements("application").single()
        assertEquals("false", app.attr("allowBackup"))
        assertEquals("false", app.attr("usesCleartextTraffic"))
        assertEquals("@xml/data_extraction_rules", app.attr("dataExtractionRules"))
        assertEquals("@xml/network_security_config", app.attr("networkSecurityConfig"))
        // The merged manifest of a debug variant carries debuggable=true from the build; the source manifest must not.
        assertTrue("the source manifest does not set debuggable", !java.io.File("src/main/AndroidManifest.xml").readText().contains("debuggable"))
        assertEquals("supportsRtl", "true", app.attr("supportsRtl"))
    }

    /** What a query says: the action, and the scheme or type of its data if it has one. */
    private fun shape(i: org.w3c.dom.Element): String {
        val action = i.children("action").map { it.attr("name") }.single()
        val data = i.children("data").map { d -> d.attr("scheme")?.let { "scheme:$it" } ?: d.attr("mimeType")?.let { "type:$it" } ?: "?" }
        val cat = i.children("category").map { it.attr("name") }
        return (listOf(action) + cat + data).joinToString(" ")
    }

    @Test
    fun queriesAreTheLauncherLookupsAndExactlyTheIntentsOfTheHandOffCatalogue() {
        val queries = doc.elements("queries")
        assertEquals(1, queries.size)
        assertTrue("no <package> or <provider> query", queries.single().children("package").isEmpty() && queries.single().children("provider").isEmpty())
        val got = queries.single().children("intent").map { shape(it) }
        assertEquals("no query is declared twice", got.size, got.toSet().size)
        val launcher = setOf("android.intent.action.MAIN android.intent.category.LAUNCHER", "android.intent.action.MAIN android.intent.category.HOME")
        // the hand-off and clock rows of docs/PHONE-COVERAGE-SPEC.md 5.3, one per intent the catalogue builds (its own list: the accounts phases add theirs beside it)
        val handOff = setOf(
            "android.intent.action.DIAL scheme:tel", "android.intent.action.VIEW scheme:geo", "android.intent.action.VIEW scheme:https", "android.intent.action.WEB_SEARCH",
            "android.media.action.MEDIA_PLAY_FROM_SEARCH", "android.media.action.STILL_IMAGE_CAMERA", "android.media.action.VIDEO_CAMERA",
            "android.intent.action.SHOW_ALARMS", "android.intent.action.SHOW_TIMERS", "android.intent.action.SET_ALARM", "android.intent.action.SET_TIMER",
            "android.intent.action.DISMISS_ALARM", "android.intent.action.SNOOZE_ALARM",
            "android.settings.WIFI_SETTINGS", "android.settings.BLUETOOTH_SETTINGS", "android.settings.DISPLAY_SETTINGS", "android.settings.SOUND_SETTINGS",
            "android.settings.AIRPLANE_MODE_SETTINGS", "android.settings.BATTERY_SAVER_SETTINGS", "android.settings.LOCATION_SOURCE_SETTINGS", "android.settings.WIRELESS_SETTINGS",
            "android.settings.DATA_USAGE_SETTINGS", "android.settings.NFC_SETTINGS", "android.settings.DATE_SETTINGS", "android.settings.LOCALE_SETTINGS",
            "android.settings.INTERNAL_STORAGE_SETTINGS", "android.settings.NIGHT_DISPLAY_SETTINGS", "android.settings.CAST_SETTINGS", "android.settings.ZEN_MODE_PRIORITY_SETTINGS",
            "android.settings.panel.action.INTERNET_CONNECTIVITY", "android.settings.panel.action.WIFI", "android.settings.panel.action.VOLUME", "android.settings.panel.action.NFC",
            "android.intent.action.SENDTO scheme:smsto", "android.intent.action.SENDTO scheme:mailto",
            "android.intent.action.INSERT type:vnd.android.cursor.dir/event", "android.intent.action.INSERT type:vnd.android.cursor.dir/contact",
        )
        assertEquals(launcher + handOff, got.toSet())
        // and none of the actions the spec never offers (5.3, "Never in the catalogue"), compared by the whole action name
        val actions = got.map { it.substringBefore(' ') }.toSet()
        val never = listOf(
            "android.settings.SETTINGS", "android.settings.APPLICATION_SETTINGS", "android.settings.MANAGE_ALL_APPLICATIONS_SETTINGS", "android.settings.SECURITY_SETTINGS",
            "android.settings.PRIVACY_SETTINGS", "android.settings.ACCESSIBILITY_SETTINGS", "android.settings.action.MANAGE_WRITE_SETTINGS", "android.settings.NOTIFICATION_POLICY_ACCESS_SETTINGS",
            "android.settings.HOME_SETTINGS", "android.settings.INPUT_METHOD_SETTINGS", "android.settings.APPLICATION_DEVELOPMENT_SETTINGS", "android.intent.action.CALL",
            "android.intent.action.SEND", "android.intent.action.DELETE", "android.intent.action.UNINSTALL_PACKAGE", "android.intent.action.INSTALL_PACKAGE",
        )
        for (n in never) assertTrue(n, n !in actions)
    }

    @Test
    fun theSdkLevelsAreTheOnesOfSpec12() {
        val sdk = doc.elements("uses-sdk").single()
        assertEquals("31", sdk.attr("minSdkVersion"))
        assertEquals("37", sdk.attr("targetSdkVersion"))
    }
}
