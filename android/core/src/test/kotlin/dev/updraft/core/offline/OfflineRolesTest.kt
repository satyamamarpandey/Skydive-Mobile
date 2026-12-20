package dev.updraft.core.offline

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the on-device model may be used, and as what: a planner only after the gate, for this exact pack, on this phone. */
class OfflineRolesTest {
    private val pack = PackManifest.parse(lockFor("m.bin" to "x".toByteArray())).packs.single()
    private val other = PackManifest.parse(lockFor("m.bin" to "y".toByteArray())).packs.single()
    private val suite = EvalSuite.sha256("suite")
    private fun rec(p: Pack = pack, passed: Int = 36, total: Int = 40, s: String = suite) = EvalRecord(p.id, p.fingerprint, s, passed, total, 900, 1L)
    private fun role(runtime: Boolean = true, status: PackStatus = PackStatus.Verified, p: Pack? = pack, r: EvalRecord? = null) = OfflineRoles.role(runtime, status, p, r, suite)

    @Test fun withoutARuntimeThereIsNoRoleWhateverElseIsTrue() = assertEquals(OfflineRole.NONE, role(runtime = false, r = rec()))

    @Test fun withoutAVerifiedPackThereIsNoRole() {
        assertEquals(OfflineRole.NONE, role(p = null))
        assertEquals(OfflineRole.NONE, role(status = PackStatus.NotInstalled, r = rec()))
        assertEquals(OfflineRole.NONE, role(status = PackStatus.Corrupt("m.bin"), r = rec()))
    }

    @Test fun aSpeechPackIsNeverAModel() {
        val w = PackManifest.parse(lockFor("w.onnx" to "x".toByteArray(), kind = "whisper")).packs.single()
        assertEquals(OfflineRole.NONE, role(p = w, r = rec(w)))
    }

    @Test fun beforeTheEvaluationItIsAHelperOnly() = assertEquals(OfflineRole.HELPER, role(r = null))

    @Test fun afterAPassingEvaluationOfThisPackItIsAPlanner() = assertEquals(OfflineRole.PLANNER, role(r = rec(passed = 32)))

    @Test fun aFailingEvaluationLeavesItAHelper() = assertEquals(OfflineRole.HELPER, role(r = rec(passed = 31)))

    @Test fun anEvaluationOfAnotherPackOrAnotherSuiteDoesNotCount() {
        assertEquals(OfflineRole.HELPER, role(r = rec(other)))
        assertEquals(OfflineRole.HELPER, role(r = rec(s = EvalSuite.sha256("another suite"))))
        assertEquals(OfflineRole.HELPER, role(r = rec().copy(packId = "someone-else")))
    }

    @Test fun aPartialRunNeverMakesAPlanner() = assertEquals(OfflineRole.HELPER, role(r = rec(passed = 20, total = 20)))

    @Test fun theSettingIsHiddenWithoutARuntimeOrWithoutAPinnedModelPack() {
        val m = PackManifest.parse(lockFor("m.bin" to "x".toByteArray()))
        assertTrue(OfflineRoles.settingVisible(true, m))
        assertFalse(OfflineRoles.settingVisible(false, m))
        assertFalse(OfflineRoles.settingVisible(true, PackManifest.EMPTY))
        assertFalse(OfflineRoles.settingVisible(true, PackManifest.parse(lockFor("w.onnx" to "x".toByteArray(), kind = "whisper"))))
    }

    @Test fun aHelperGetsOnlyTheFirstCommandLineAndAPlannerGetsAll() = runBlocking {
        val m = ScriptModel { listOf("tap #1\nscr", "oll 0 0 0 300\nsay \"x\"\n") }
        val req = dev.updraft.core.provider.ModelRequest("s", emptyList())
        assertEquals(listOf("tap #1\n"), OfflineStreams.forRole(OfflineRole.HELPER, m).stream(req).toList())
        assertEquals("tap #1\nscroll 0 0 0 300\nsay \"x\"\n", OfflineStreams.forRole(OfflineRole.PLANNER, m).stream(req).toList().joinToString(""))
        assertEquals(emptyList<String>(), OfflineStreams.forRole(OfflineRole.NONE, m).stream(req).toList())
    }

    @Test fun aHelperSkipsBlankLinesAndKeepsAnUnfinishedLine() = runBlocking {
        val req = dev.updraft.core.provider.ModelRequest("s", emptyList())
        assertEquals(listOf("press home\n"), OfflineStreams.forRole(OfflineRole.HELPER, ScriptModel { listOf("\n\n", "press home") }).stream(req).toList())
        assertEquals(emptyList<String>(), OfflineStreams.forRole(OfflineRole.HELPER, ScriptModel { listOf("\n  \n") }).stream(req).toList())
    }
}
