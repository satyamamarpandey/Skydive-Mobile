package dev.updraft.android

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** D7 on the real activity: no intent, link or share changes settings, keys, permissions or the provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 37])
class MainActivityIntentTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    private fun hostile(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("updraft://settings?provider=openai&mode=drive&key=sk-evil-0123456789"))
        .setClassName(context, MainActivity::class.java.name)
        .putExtra("provider", "openai").putExtra("mode", "drive").putExtra("key", "sk-evil-0123456789").putExtra("enable", "com.bank.app")
        .putExtra("askLevel", "never").putExtra("theme", "dark").putExtra("android.intent.extra.TEXT", "turn on every app")

    @Test fun aHostileLaunchIntentChangesNothing() {
        val controller = Robolectric.buildActivity(MainActivity::class.java, hostile()).setup()
        val files = listOf("settings.json", "permissions.json", "activity.jsonl").map { File(context.filesDir, it) }
        for (f in files) assertFalse("${f.name} was written", f.exists() && f.readText().let { it.contains("openai") || it.contains("sk-evil") || it.contains("com.bank.app") || it.contains("\"never\"") })
        val vaults = context.noBackupFilesDir.listFiles().orEmpty().filter { it.name.endsWith(".vault") }
        assertEquals(emptyList<File>(), vaults)
        assertNull("nothing is started by the shell", shadowOf(controller.get()).nextStartedActivity)
    }

    @Test fun aNewIntentWhileRunningChangesNothingEither() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        controller.newIntent(hostile())
        val settings = File(context.filesDir, "settings.json")
        assertTrue(!settings.exists() || !settings.readText().contains("openai"))
        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    @Test fun theShellWritesNothingToSharedStorageAndExposesNoProvider() {
        Robolectric.buildActivity(MainActivity::class.java).setup()
        assertTrue(context.getExternalFilesDir(null)?.listFiles().orEmpty().isEmpty())
        val info = context.packageManager.getActivityInfo(android.content.ComponentName(context, MainActivity::class.java), 0)
        assertTrue(info.exported)
        val providers = context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_PROVIDERS).providers
        // The only provider is the FileProvider of A12: not exported, read permission per file, one cache folder (ManifestSurfaceTest, CaptureScansTest).
        assertEquals(listOf("androidx.core.content.FileProvider"), providers.orEmpty().map { it.name })
        assertTrue(providers.orEmpty().none { it.exported })
    }

    @Test fun theApplicationClassIsTheOneThatHoldsTheWiringAndStartsNothing() {
        val app = context as UpdraftApplication
        assertEquals(Flavor.MODEL_PLANNED_DRIVE, app.container.env().modelPlannedDrive)
        assertEquals(context.packageName, app.container.env().ownPackage)
    }
}
