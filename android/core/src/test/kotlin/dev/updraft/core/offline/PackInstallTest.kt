package dev.updraft.core.offline

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The download of a pack: only on a request a touch made, only the pinned bytes, and a pack that is whole or not there. */
class PackInstallTest {
    private val a = ByteArray(200_000) { (it * 7).toByte() }
    private val b = ByteArray(50_000) { (it * 3).toByte() }
    private val root = tmp()
    private val store = FilePackStore(root)
    private val fetcher = FakeFetcher().also { it.put("a.bin", a); it.put("b.bin", b) }
    private var manifest = PackManifest.parse(lockFor("a.bin" to a, "b.bin" to b))
    private val installer = PackInstaller({ manifest }, store, fetcher)
    private val req = DownloadRequest.fromTouch("gemma-test")

    private fun run(r: DownloadRequest = req, progress: (Long, Long) -> Unit = { _, _ -> }) = runBlocking { installer.install(r, progress) }

    @Test fun aPackWhoseBytesMatchIsInstalledAndVerified() {
        val r = run()
        assertTrue(r is InstallResult.Installed)
        val pack = manifest.packs.single()
        assertEquals(PackStatus.Verified, installer.status(pack))
        assertEquals(listOf("a.bin", "b.bin"), store.installedFiles("gemma-test"))
        assertEquals(a.toList(), store.fileFor("gemma-test", "a.bin").readBytes().toList())
    }

    @Test fun aHashMismatchRefusesThePackAndLeavesNothingBehind() {
        val bad = a.copyOf().also { it[100] = (it[100] + 1).toByte() }
        fetcher.put("a.bin", bad)
        val r = run() as InstallResult.Refused
        assertEquals(InstallRefusal.HASH_MISMATCH, r.why)
        assertEquals("a.bin", r.file)
        assertEquals(PackStatus.NotInstalled, installer.status(manifest.packs.single()))
        assertTrue(store.installedFiles("gemma-test").isEmpty())
        assertFalse(File(root, "gemma-test").exists())
    }

    @Test fun aSecondFileThatFailsTheHashRemovesTheFirstToo() {
        fetcher.put("b.bin", b.copyOf().also { it[0] = (it[0] + 1).toByte() })
        val r = run() as InstallResult.Refused
        assertEquals(InstallRefusal.HASH_MISMATCH, r.why)
        assertEquals("b.bin", r.file)
        assertFalse("nothing of a failed pack stays", File(root, "gemma-test").exists())
    }

    @Test fun moreBytesThanPinnedAbortTheDownload() {
        fetcher.put("a.bin", a + ByteArray(10))
        fetcher.announce = null
        val r = run() as InstallResult.Refused
        assertEquals(InstallRefusal.SIZE_MISMATCH, r.why)
    }

    @Test fun fewerBytesThanPinnedAreRefused() {
        fetcher.put("a.bin", a.copyOf(a.size - 1))
        fetcher.announce = a.size.toLong() // the server lies about its length
        assertEquals(InstallRefusal.SIZE_MISMATCH, (run() as InstallResult.Refused).why)
    }

    @Test fun anAnnouncedLengthThatIsNotThePinnedOneIsRefusedBeforeAnyByteIsRead() {
        fetcher.announce = a.size + 5L
        assertEquals(InstallRefusal.SIZE_MISMATCH, (run() as InstallResult.Refused).why)
        assertFalse(File(root, "gemma-test").exists())
    }

    @Test fun aNetworkFailureIsNotAnInstallAndCleansUp() {
        fetcher.failing.add("https://models.example.com/b.bin")
        assertEquals(InstallRefusal.NETWORK, (run() as InstallResult.Refused).why)
        assertTrue(store.installedFiles("gemma-test").isEmpty())
        assertFalse(File(root, "gemma-test").exists())
    }

    @Test fun anUnknownPackIsRefusedAndNothingIsFetched() {
        val r = run(DownloadRequest.fromTouch("not-in-the-manifest")) as InstallResult.Refused
        assertEquals(InstallRefusal.UNKNOWN_PACK, r.why)
        assertTrue(fetcher.opened.isEmpty())
    }

    @Test fun theAddressesComeFromTheManifestOnlyNeverFromTheRequest() {
        run()
        assertEquals(listOf("https://models.example.com/a.bin", "https://models.example.com/b.bin"), fetcher.opened)
    }

    @Test fun anInstalledPackIsNotDownloadedAgain() {
        run()
        fetcher.opened.clear()
        assertEquals(InstallRefusal.ALREADY_INSTALLED, (run() as InstallResult.Refused).why)
        assertTrue(fetcher.opened.isEmpty())
    }

    @Test fun aFileChangedAfterTheInstallIsCorruptAndNeverVerified() {
        run()
        val f = store.fileFor("gemma-test", "a.bin")
        f.writeBytes(f.readBytes().also { it[5] = (it[5] + 1).toByte() })
        assertEquals(PackStatus.Corrupt("a.bin"), installer.status(manifest.packs.single()))
        f.delete()
        assertEquals(PackStatus.Corrupt("a.bin"), installer.status(manifest.packs.single()))
    }

    @Test fun aFileOfTheRightSizeButOtherBytesIsCorrupt() {
        run()
        store.fileFor("gemma-test", "b.bin").writeBytes(ByteArray(b.size))
        assertEquals(PackStatus.Corrupt("b.bin"), installer.status(manifest.packs.single()))
    }

    @Test fun deleteRemovesEverythingOfThePack() {
        run()
        assertTrue(installer.delete(manifest.packs.single()))
        assertEquals(PackStatus.NotInstalled, installer.status(manifest.packs.single()))
        assertFalse(File(root, "gemma-test").exists())
    }

    @Test fun progressCountsBytesUpToTheTotal() {
        val seen = ArrayList<Long>()
        run { done, total -> assertEquals(a.size + b.size.toLong(), total); seen.add(done) }
        assertEquals(a.size + b.size.toLong(), seen.last())
        assertEquals(seen.sorted(), seen)
    }

    @Test fun notEnoughSpaceRefusesBeforeDownloading() {
        val small = object : PackStore by store { override fun freeBytes() = 10L }
        val r = runBlocking { PackInstaller({ manifest }, small, fetcher).install(req) } as InstallResult.Refused
        assertEquals(InstallRefusal.NOT_ENOUGH_SPACE, r.why)
        assertTrue(fetcher.opened.isEmpty())
    }

    @Test fun cancellingTheDownloadRemovesTheParts() {
        val job = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = PackFetcher { url ->
            val inner = fetcher.open(url)
            FetchResponse(object : java.io.InputStream() {
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(b: ByteArray): Int { job.complete(Unit); throw CancellationException("stop") }
            }, inner.length)
        }
        try { runBlocking { PackInstaller({ manifest }, store, slow).install(req) } } catch (_: CancellationException) { /* expected */ }
        assertFalse(File(root, "gemma-test").exists())
    }

    @Test fun theStoreRefusesAPathOutsideItsFolder() {
        for (bad in listOf("../x", "a/../../x")) {
            assertTrue(bad, try { store.fileFor("gemma-test", bad); false } catch (_: java.io.IOException) { true })
        }
        assertTrue(try { store.delete("../outside"); false } catch (_: java.io.IOException) { true })
        assertNull(null)
    }
}
