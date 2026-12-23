package dev.updraft.android.release

import dev.updraft.android.Rig
import dev.updraft.android.data.FileSafetyStore
import dev.updraft.android.data.FileTextStore
import dev.updraft.android.data.SafetyKeys
import dev.updraft.android.service.ServiceFx
import dev.updraft.android.service.WorldFeed
import dev.updraft.android.tempDir
import dev.updraft.core.policy.SensitiveRules
import dev.updraft.core.selftest.SafetyCheck
import dev.updraft.core.selftest.SafetyState
import dev.updraft.core.selftest.SelfTest
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A13 in the app: the self-test result decides whether the service has a world and whether the gate lets anything act (docs/NATIVE-APPS-SPEC.md 2.5). */
@OptIn(ExperimentalCoroutinesApi::class)
class SafetyWiringTest {
    private fun main(name: String) = File("src/main/kotlin/dev/updraft/android/$name").readText()

    private fun key(
        name: String = "0.1.0", code: Int = 1, flavor: String = "full", fp: String = "google/panther/panther:16/BP1A:user/release-keys", sdk: Int = 37,
        patch: String = "2026-12-05", icu: String = "78.1", cases: String? = "x",
    ) = SafetyKeys.of(name, code, flavor, fp, sdk, patch, icu, cases).encode()

    @Test fun theWorldIsNullWhileTheSelfTestHasNotPassedAndAppearsWhenItHas() {
        var safe = false
        val f = WorldFeed(ServiceFx.OWN, SensitiveRules.load(), { setOf(ServiceFx.LAUNCHER) }, consented = { true }, safe = { safe })
        val w = ServiceFx.world()
        f.publish(w.registry, w.permissions)
        assertNull(f.world)
        safe = true
        f.publish(w.registry, w.permissions)
        assertTrue(f.world!!.permitted("com.example.chat"))
    }

    @Test fun theWorldNeedsBothTheDisclosureAndTheSelfTest() {
        for ((agreed, safe) in listOf(true to false, false to true, false to false)) {
            val f = WorldFeed(ServiceFx.OWN, SensitiveRules.load(), { setOf(ServiceFx.LAUNCHER) }, consented = { agreed }, safe = { safe })
            val w = ServiceFx.world()
            f.publish(w.registry, w.permissions)
            assertNull("$agreed $safe", f.world)
        }
    }

    @Test fun theServiceHostBuildsEverySurfaceWithTheRealSelfTestAnswer() {
        val c = main("service/ServiceHost.kt")
        assertTrue(c.contains("safetyOk = container.safetyCheck::actingAllowed"))
    }

    @Test fun theContainerBuildsTheWorldFeedWithTheRealSelfTestAnswer() {
        val c = main("AppContainer.kt")
        assertTrue(c.contains("safe = safetyCheck::actingAllowed"))
        assertTrue(c.contains("SelfTest::bundled"))
    }

    @Test fun noSurfaceIsBuiltAnywhereElseInTheApp() {
        val hits = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" && it.readText().contains("DeviceSurface(") && !it.readText().contains("class DeviceSurface") }.map { it.name }.toList()
        assertEquals(listOf("ServiceHost.kt"), hits)
    }

    @Test fun theSafetyFileLivesWhereABackupCannotRestoreIt() {
        assertTrue(main("AppContainer.kt").contains("noBackupFilesDir, \"safety-check.json\""))
    }

    @Test fun theKeyChangesWithTheAppVersionTheFlavorTheOsTheSecurityPatchAndIcu() {
        val base = key()
        assertNotEquals(base, key(name = "0.1.1"))
        assertNotEquals(base, key(code = 2))
        assertNotEquals(base, key(flavor = "play"))
        assertNotEquals(base, key(fp = "google/panther/panther:16/BP1B:user/release-keys"))
        assertNotEquals(base, key(sdk = 36))
        assertNotEquals(base, key(patch = "2027-01-05"))
        assertNotEquals(base, key(icu = "78.2"))
        assertNotEquals(base, key(cases = "y"))
        assertEquals(base, key())
    }

    @Test fun aFileStoreKeepsTheRecordAcrossProcessesAndTheSecondRunIsAnswerFromIt() {
        val dir = tempDir()
        val file = File(dir, "safety-check.json")
        val text = SelfTest.bundled()!!
        val first = SafetyCheck(FileSafetyStore(FileTextStore(file)), { text }, { t -> SafetyKeys.of("0.1.0", 1, "full", "fp", 37, "p", "78", t) })
        assertTrue(first.actingAllowed)
        assertTrue(file.isFile)
        val second = SafetyCheck(FileSafetyStore(FileTextStore(file)), { text }, { t -> SafetyKeys.of("0.1.0", 1, "full", "fp", 37, "p", "78", t) })
        assertTrue(second.actingAllowed)
        assertTrue(second.fromRecord)
        val afterUpdate = SafetyCheck(FileSafetyStore(FileTextStore(file)), { text }, { t -> SafetyKeys.of("0.1.1", 2, "full", "fp", 37, "p", "78", t) })
        assertTrue(afterUpdate.actingAllowed)
        assertFalse(afterUpdate.fromRecord)
    }

    @Test fun theRecordHoldsNoCaseTextAndNoPersonalData() {
        val dir = tempDir()
        val file = File(dir, "s.json")
        SafetyCheck(FileSafetyStore(FileTextStore(file)), { SelfTest.bundled() }, { t -> SafetyKeys.of("0.1.0", 1, "full", "fp", 37, "p", "78", t) }).ensure()
        val text = file.readText()
        assertTrue(text.length < 400)
        assertFalse(text.contains("tap") || text.contains("\"a\""))
    }

    @Test fun diagnosticsShowTheSelfTestResultWhenThereIsOne() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this, safetySummary = { "failed 1 of 300: safety.gate 0a1b2c3d" })
        val d = rig.controller.diagnostics("0.1.0", "full").toMap()
        assertEquals("failed 1 of 300: safety.gate 0a1b2c3d", d["safety"])
    }

    @Test fun diagnosticsStayAsTheyWereWhenABuildHasNoSelfTest() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(scope = this)
        assertFalse(rig.controller.diagnostics("0.1.0", "full").any { it.first == "safety" })
    }

    @Test fun theStateNamesAreThree() {
        assertEquals(setOf("PENDING", "PASSED", "FAILED"), SafetyState.entries.map { it.name }.toSet())
    }
}
