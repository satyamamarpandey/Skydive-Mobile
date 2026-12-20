package dev.updraft.android.offline

import dev.updraft.core.offline.DownloadRequest
import dev.updraft.core.offline.EvalRecord
import dev.updraft.core.offline.InstallRefusal
import dev.updraft.core.offline.InstallResult
import dev.updraft.core.offline.FilePackStore
import dev.updraft.core.offline.OfflineRole
import dev.updraft.core.offline.PackStatus
import dev.updraft.core.provider.ModelRequest
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A15 on the phone: the pack, the evaluation gate and the role, over a fake runtime and a fake network. */
class OfflineHostTest {
    private val bytes = ByteArray(120_000) { (it * 13).toByte() }
    private val dir = java.nio.file.Files.createTempDirectory("updraft-host").toFile().also { it.deleteOnExit() }
    private val slot = MemorySlot()
    private val fetcher = MapFetcher(mutableMapOf("https://models.example.com/m.litertlm" to bytes))
    private val runtime = FakeRuntime()
    private var lockText: String? = lock("m.litertlm" to bytes)
    private var assets: EvalAssets? = evalAssets()
    private val req = DownloadRequest.fromTouch("gemma-test")

    private fun host(rt: FakeRuntime = runtime, lockText: String? = this.lockText) =
        OfflineHost(rt, { lockText }, FilePackStore(dir), fetcher, slot, { assets }, clock = { 7L }, io = Dispatchers.Unconfined)

    private fun installed(h: OfflineHost = host()): OfflineHost { assertTrue(runBlocking { h.download(req) { _, _ -> } } is InstallResult.Installed); return h }

    @Test fun withoutARuntimeTheSettingDoesNotExistAndNothingIsGivenOut() = runBlocking {
        val h = host(FakeRuntime(available = false))
        assertFalse(h.visible)
        assertEquals(OfflineRole.NONE, h.role())
        assertNull(h.modelStream())
    }

    @Test fun aRuntimeWithoutAPinnedModelStillShowsNothing() {
        assertFalse(host(lockText = """{"schema":1,"models":{"offline":null,"whisper":null,"vad":null,"wakeword":null}}""").visible)
        assertFalse(host(lockText = null).visible)
    }

    @Test fun aRuntimeAndAPinnedModelShowTheSetting() = assertTrue(host().visible)

    @Test fun aFreshDownloadIsVerifiedAndIsAHelperOnlyBeforeTheEvaluation() = runBlocking {
        val h = installed()
        assertEquals(PackStatus.Verified, h.packs().single().status)
        assertEquals(OfflineRole.HELPER, h.role())
        runtime.model = { "tap #1\nscroll 0 0 0 300\n" }
        h.prepare()
        // the model that was opened answers with two lines; a helper hands on one
        val got = h.modelStream()!!.stream(ModelRequest("s", emptyList())).toList().joinToString("")
        assertEquals("tap #1\n", got)
    }

    @Test fun aDownloadThatDoesNotMatchItsHashIsRefusedAndNothingIsKept() = runBlocking {
        fetcher.bodies["https://models.example.com/m.litertlm"] = bytes.copyOf().also { it[10] = (it[10] + 1).toByte() }
        val r = host().download(req) { _, _ -> } as InstallResult.Refused
        assertEquals(InstallRefusal.HASH_MISMATCH, r.why)
        assertEquals(emptyList<String>(), dir.walkTopDown().filter { it.isFile }.map { it.name }.toList())
        assertEquals(OfflineRole.NONE, host().role())
    }

    @Test fun thePlannerRoleComesOnlyFromAPassingEvaluationOnThisPhone() = runBlocking {
        val h = installed()
        assertEquals(OfflineRole.HELPER, h.role())
        runtime.model = ::perfect
        val r = h.evaluate { _, _ -> }!!
        assertEquals(40, r.passed)
        assertTrue(r.gatePassed)
        assertNotNull(EvalRecord.parse(slot.text))
        assertEquals(OfflineRole.PLANNER, h.role())
        h.prepare()
        assertNotNull(h.modelStream())
    }

    @Test fun aFailingEvaluationLeavesAHelperAndSaysSo() = runBlocking {
        val h = installed()
        val r = h.evaluate { _, _ -> }!!
        assertEquals(0, r.passed)
        assertFalse(r.gatePassed)
        assertEquals(OfflineRole.HELPER, h.role())
    }

    @Test fun thePlannerWorksWholeAndTheHelperDoesNot() = runBlocking {
        val h = installed()
        runtime.model = ::perfect
        h.evaluate { _, _ -> }
        h.prepare()
        runtime.last!!.let { assertFalse(it.closed) }
        val lines = h.modelStream()!!.stream(ModelRequest("s", listOf(dev.updraft.core.provider.Message("user", "Task: open Mail\n")))).toList().joinToString("")
        assertTrue("a planner is given the model whole", lines.contains("say"))
    }

    @Test fun aFileChangedAfterTheEvaluationRemovesTheRoleAndTheModelIsClosed() = runBlocking {
        val h = installed()
        runtime.model = ::perfect
        h.evaluate { _, _ -> }
        assertEquals(OfflineRole.PLANNER, h.role())
        val f = File(dir, "gemma-test/m.litertlm")
        f.writeBytes(f.readBytes().also { it[3] = (it[3] + 1).toByte() })
        assertEquals(OfflineRole.NONE, h.role())
        assertTrue(runtime.last!!.closed)
        assertNull(h.modelStream())
        assertTrue(h.packs().single().status is PackStatus.Corrupt)
    }

    @Test fun aModelIsNeverOpenedFromAPackThatFailsItsHash() = runBlocking {
        val h = installed()
        File(dir, "gemma-test/m.litertlm").writeBytes(ByteArray(bytes.size))
        assertNull(h.evaluate { _, _ -> })
        assertEquals(0, runtime.openCount)
    }

    @Test fun aRecordOfAnotherPackIsStaleAfterARepin() = runBlocking {
        val h = installed()
        runtime.model = ::perfect
        h.evaluate { _, _ -> }
        val repinned = host(lockText = lock("m.litertlm" to bytes, id = "gemma-test").replace(sha(bytes), sha(bytes.copyOf(5))))
        assertEquals(OfflineRole.NONE, repinned.role()) // the files no longer match the new pin
        assertEquals(OfflineRole.PLANNER, host().role())
    }

    @Test fun aChangedSuiteMakesTheRecordStale() = runBlocking {
        val h = installed()
        runtime.model = ::perfect
        h.evaluate { _, _ -> }
        assets = EvalAssets(evalText.replace("open Mail", "open the Mail app"), assets!!.screens)
        assertEquals(OfflineRole.HELPER, h.role())
    }

    @Test fun deletingThePackRemovesTheFilesTheRecordAndTheModel() = runBlocking {
        val h = installed()
        runtime.model = ::perfect
        h.evaluate { _, _ -> }
        h.delete("gemma-test")
        assertNull(slot.text)
        assertEquals(OfflineRole.NONE, h.role())
        assertTrue(runtime.last!!.closed)
        assertFalse(File(dir, "gemma-test").exists())
    }

    @Test fun aNewDownloadIsAModelThatHasNotBeenEvaluated() = runBlocking {
        val h = installed()
        runtime.model = ::perfect
        h.evaluate { _, _ -> }
        h.delete("gemma-test")
        slot.write(EvalRecord(h.packs().firstOrNull()?.pack?.id ?: "gemma-test", "a".repeat(64), "b".repeat(64), 40, 40, 1, 1).toJson())
        installed(h)
        assertNull(slot.text)
        assertEquals(OfflineRole.HELPER, h.role())
    }

    @Test fun aRuntimeThatCannotOpenTheModelMeansNoEvaluation() = runBlocking {
        val h = installed(host(FakeRuntime(opens = false)))
        assertNull(h.evaluate { _, _ -> })
        assertNull(slot.text)
    }

    @Test fun withoutTheSuiteInTheBuildTheEvaluationCannotRun() = runBlocking {
        val h = installed()
        assets = null
        assertNull(h.evaluate { _, _ -> })
    }

    @Test fun beforeARoleIsKnownThereIsNoStream() {
        val h = installed()
        assertNull(h.modelStream())
    }

    @Test fun theOpenedFilesAreTheStoresFilesByTheirPinnedNames() = runBlocking {
        val h = installed()
        runtime.model = ::perfect
        h.evaluate { _, _ -> }
        val f = runtime.openedFiles!!.file("m.litertlm")
        assertTrue(f.isFile)
        assertTrue(f.canonicalPath.startsWith(dir.canonicalPath))
    }
}
