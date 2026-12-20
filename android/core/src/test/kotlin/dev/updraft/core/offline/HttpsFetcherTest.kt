package dev.updraft.core.offline

import dev.updraft.core.provider.MockHosted
import java.io.IOException
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The download itself: TLS only, redirects checked one by one, and nothing else reaches the network. */
class HttpsFetcherTest {
    private val mock = MockHosted()
    private val fetcher = HttpsPackFetcher(client = mock.client)

    @After fun stop() { try { mock.close() } catch (_: AssertionError) { /* a socket still draining */ } }

    private fun read(url: String): ByteArray = fetcher.open(url).use { it.body.readBytes() }

    @Test fun theBytesArriveOverTlsWithTheirLength() {
        mock.server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(1000) { 5 })))
        val r = fetcher.open("https://models.example.com/m.bin")
        assertEquals(1000L, r.length)
        assertEquals(1000, r.body.readBytes().size)
        r.close()
        assertEquals("/m.bin", mock.server.takeRequest().path)
    }

    @Test fun aRedirectIsFollowedByHandAndChecked() {
        mock.server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://cdn.example.com/real.bin"))
        mock.server.enqueue(MockResponse().setBody("ok"))
        assertEquals("ok", String(read("https://models.example.com/m.bin")))
        assertEquals(listOf("https://models.example.com/m.bin", "https://cdn.example.com/real.bin"), mock.seen)
    }

    @Test fun aRedirectToCleartextIsRefused() {
        mock.server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://cdn.example.com/real.bin"))
        assertTrue(try { read("https://models.example.com/m.bin"); false } catch (_: IOException) { true })
        assertEquals("the cleartext address was never requested", 1, mock.seen.size)
    }

    @Test fun aLoopOfRedirectsEnds() {
        repeat(6) { mock.server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://models.example.com/again")) }
        assertTrue(try { read("https://models.example.com/m.bin"); false } catch (_: IOException) { true })
    }

    @Test fun aCleartextAddressIsRefusedWithoutAConnection() {
        assertTrue(try { read("http://models.example.com/m.bin"); false } catch (_: IOException) { true })
        assertTrue(mock.seen.isEmpty())
    }

    @Test fun anErrorStatusIsAFailureNotABody() {
        mock.server.enqueue(MockResponse().setResponseCode(404).setBody("not found"))
        assertTrue(try { read("https://models.example.com/m.bin"); false } catch (e: IOException) { e.message!!.contains("404") })
    }

    @Test fun theWholeInstallRunsOverTheFetcher() {
        val bytes = ByteArray(300_000) { (it % 251).toByte() }
        mock.server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val manifest = PackManifest.parse(lockFor("m.bin" to bytes))
        val inst = PackInstaller({ manifest }, FilePackStore(tmp()), fetcher)
        val r = kotlinx.coroutines.runBlocking { inst.install(DownloadRequest.fromTouch("gemma-test")) }
        assertTrue(r is InstallResult.Installed)
        assertEquals(PackStatus.Verified, inst.status(manifest.packs.single()))
    }
}
