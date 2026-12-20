package dev.updraft.android.ui

import dev.updraft.android.MemoryTextStore
import dev.updraft.android.Rig
import dev.updraft.android.model.Dest
import dev.updraft.android.model.PackView
import dev.updraft.android.offline.FakeOfflinePort
import dev.updraft.android.offline.lock
import dev.updraft.android.ui.ComposeHarness.Companion.label
import dev.updraft.core.offline.OfflineRole
import dev.updraft.core.offline.PackManifest
import dev.updraft.core.offline.PackStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A15 screens: the on-device section is absent (not disabled) without a runtime and a pinned model, and Download is a tap. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = ComposeHarness.PHONE)
class OfflineScreenTest {
    private val pack = PackManifest.parse(lock("m.litertlm" to ByteArray(5_000_000) { 1 })).packs.single()

    private fun port(status: PackStatus, role: OfflineRole = OfflineRole.NONE, visible: Boolean = true) = FakeOfflinePort(visible).also { it.views = listOf(PackView(pack, status, null)); it.currentRole = role }

    private fun open(p: FakeOfflinePort?): Pair<Rig, ComposeHarness> {
        val r = Rig(scope = TestScope(UnconfinedTestDispatcher()), settingsStore = MemoryTextStore("""{"schema":1,"onboarded":true}"""), offline = p).also { it.controller.scan(silent = true) }
        r.controller.navigate(Dest.Settings)
        return r to ComposeHarness { UpdraftApp(r.controller) }
    }

    @Test fun withoutAPortOrWithAHiddenOneThereIsNoSectionAtAll() {
        for (p in listOf(null, port(PackStatus.NotInstalled, visible = false))) {
            val h = open(p).second
            val all = h.nodes().mapNotNull { it.label() } + h.texts()
            assertTrue(all.none { it.contains("On-device model") || it.contains("on-device model") })
        }
    }

    @Test fun anUninstalledPackShowsItsLicenceSizeAndHostAndOnlyADownloadButton() {
        val h = open(port(PackStatus.NotInstalled)).second
        val texts = h.texts()
        assertTrue(texts.toString(), texts.any { it.contains("Test model (Apache-2.0), 5 MB from models.example.com") })
        assertTrue(texts.contains("Read it first."))
        assertNotNull(h.find("Download Test model"))
        assertNull(h.find("Run the evaluation (40 tasks)"))
        assertNull(h.find("Delete Test model"))
    }

    @Test fun theDownloadButtonIsATapThatMakesTheRequestOfThatPack() {
        val p = port(PackStatus.NotInstalled)
        val (_, h) = open(p)
        h.click("Download Test model")
        assertEquals(listOf("gemma-test"), p.downloads)
    }

    @Test fun aVerifiedPackOffersTheEvaluationAndDeleteAndSaysWhatTheRoleIs() {
        val p = port(PackStatus.Verified, OfflineRole.HELPER)
        val (_, h) = open(p)
        assertTrue(h.texts().any { it.startsWith("Helper only") })
        h.click("Run the evaluation (40 tasks)")
        assertEquals(1, p.evaluations)
        h.click("Delete Test model")
        assertEquals(listOf("gemma-test"), p.deletes)
    }

    @Test fun aDamagedPackCanOnlyBeDeleted() {
        val h = open(port(PackStatus.Corrupt("m.litertlm"))).second
        assertTrue(h.texts().any { it.startsWith("Damaged") })
        assertNull(h.find("Download Test model"))
        assertNotNull(h.find("Delete Test model"))
    }

    @Test fun theSwitchIsOffUntilTheModelHasARole() {
        val (_, h) = open(port(PackStatus.NotInstalled, OfflineRole.NONE))
        val sw = h.nodes().first { it.label()?.startsWith("Use the on-device model") == true }
        assertTrue(sw.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled))
    }
}
