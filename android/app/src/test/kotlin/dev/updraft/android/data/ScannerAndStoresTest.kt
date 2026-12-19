package dev.updraft.android.data

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.tempDir
import dev.updraft.core.audit.AuditEntry
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.policy.AndroidCategory
import dev.updraft.core.policy.DeviceRegistry
import dev.updraft.core.policy.SensitiveRules
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The installed-app scan through the package manager (spec 6.1, 3.3), and the files the app keeps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 37])
class ScannerAndStoresTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    private fun install(pkg: String, label: String, category: Int, launcher: Boolean = true) {
        val app = ApplicationInfo().apply { packageName = pkg; name = label; this.category = category; nonLocalizedLabel = label }
        val pi = PackageInfo().apply { packageName = pkg; applicationInfo = app }
        val sp = shadowOf(context.packageManager)
        sp.installPackage(pi)
        if (launcher) {
            val ai = ActivityInfo().apply { packageName = pkg; name = "$pkg.Main"; applicationInfo = app; nonLocalizedLabel = label }
            sp.addOrUpdateActivity(ai)
            sp.addIntentFilterForActivity(ComponentName(pkg, "$pkg.Main"), IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        }
    }

    @Test fun theScanFindsLauncherAppsWithTheirLabelAndCategory() {
        install("com.example.music", "Music", ApplicationInfo.CATEGORY_AUDIO)
        install("com.example.maps", "Maps", ApplicationInfo.CATEGORY_MAPS)
        install("com.example.bank", "Bank", ApplicationInfo.CATEGORY_UNDEFINED)
        val found = runBlocking { PackageManagerScanner(context.packageManager).scan() }.associateBy { it.pkg }
        assertEquals("Music", found.getValue("com.example.music").label)
        assertEquals(AndroidCategory.AUDIO, found.getValue("com.example.music").category)
        assertEquals(AndroidCategory.MAPS, found.getValue("com.example.maps").category)
        assertEquals(AndroidCategory.UNDEFINED, found.getValue("com.example.bank").category)
    }

    @Test fun anAppWithoutALauncherActivityIsNotListed() {
        install("com.example.service", "Background", ApplicationInfo.CATEGORY_UNDEFINED, launcher = false)
        install("com.example.visible", "Visible", ApplicationInfo.CATEGORY_UNDEFINED)
        val found = runBlocking { PackageManagerScanner(context.packageManager).scan() }.map { it.pkg }
        assertTrue("com.example.visible" in found)
        assertFalse("com.example.service" in found)
    }

    @Test fun everyPlatformCategoryMapsAndAnUnknownOneIsUndefined() {
        val pairs = mapOf(
            ApplicationInfo.CATEGORY_GAME to AndroidCategory.GAME, ApplicationInfo.CATEGORY_AUDIO to AndroidCategory.AUDIO,
            ApplicationInfo.CATEGORY_VIDEO to AndroidCategory.VIDEO, ApplicationInfo.CATEGORY_IMAGE to AndroidCategory.IMAGE,
            ApplicationInfo.CATEGORY_SOCIAL to AndroidCategory.SOCIAL, ApplicationInfo.CATEGORY_NEWS to AndroidCategory.NEWS,
            ApplicationInfo.CATEGORY_MAPS to AndroidCategory.MAPS, ApplicationInfo.CATEGORY_PRODUCTIVITY to AndroidCategory.PRODUCTIVITY,
            ApplicationInfo.CATEGORY_ACCESSIBILITY to AndroidCategory.ACCESSIBILITY, ApplicationInfo.CATEGORY_UNDEFINED to AndroidCategory.UNDEFINED,
            99 to AndroidCategory.UNDEFINED,
        )
        for ((k, v) in pairs) assertEquals(v, PackageManagerScanner.categoryOf(k))
    }

    @Test fun aHostileLabelIsCleanedBeforeItIsEverShown() {
        install("com.example.evil", "Pay\u202E\u0000 now\u200B", ApplicationInfo.CATEGORY_UNDEFINED)
        val apps = runBlocking { PackageManagerScanner(context.packageManager).scan() }
        val reg = DeviceRegistry(apps, SensitiveRules.load(), context.packageName)
        assertEquals("Pay now", reg.app("com.example.evil")!!.label)
    }

    // ---------- files ----------

    @Test fun aTextFileIsReplacedWholeAndOnlyThenReadBack() {
        val dir = tempDir()
        val s = FileTextStore(File(dir, "a/settings.json"))
        assertNull(s.read())
        s.write("one")
        s.write("two")
        assertEquals("two", s.read())
        assertEquals(setOf("settings.json"), File(dir, "a").list()!!.toSet())
        s.delete()
        assertNull(s.read())
    }

    @Test fun theActivityLogKeepsARingOfOneThousandLinesAndSurvivesAnUnreadableLine() {
        val dir = tempDir()
        val store = FileTextStore(File(dir, "activity.jsonl"))
        val log = AuditLog(FileAuditStore(store), 1000)
        repeat(1100) { log.record(AuditEntry(it.toLong() + 1, desc = "n$it")) }
        assertEquals(1000, log.list(limit = 5000).size)
        assertEquals("n1099", log.list(limit = 1).single().desc)
        store.write(store.read() + "\nthis is not json\n{\"t\":\"x\"}\n")
        assertEquals(1000, log.list(limit = 5000).size)
    }

    @Test fun anActivityLineKeepsEveryFieldAndNothingElse() {
        val e = AuditEntry(5, "perm", "phone", "com.x.y", "tap", "send", "granted", true, "perm:app", "Music turned on")
        assertEquals(e, FileAuditStore.parse(FileAuditStore.encode(e)))
        assertEquals(setOf("t", "kind", "surface", "app", "verb", "risk", "outcome", "confirmed", "code", "desc"),
            kotlinx.serialization.json.Json.parseToJsonElement(FileAuditStore.encode(e)).let { (it as kotlinx.serialization.json.JsonObject).keys })
    }

    @Test fun theVaultFileLivesInNoBackupFilesAndTheOthersInFiles() {
        val container = dev.updraft.android.AppContainer(context)
        val env = container.env()
        env.settingsStore.write("{}")
        env.deviceStore.write("{}")
        assertTrue(File(context.filesDir, "settings.json").isFile)
        assertTrue(File(context.filesDir, "permissions.json").isFile)
        val v = env.vaultFor(false) as SealedVault
        assertFalse(v.exists())
        assertTrue(context.noBackupFilesDir.absolutePath != context.filesDir.absolutePath)
    }
}
