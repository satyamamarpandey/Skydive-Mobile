package dev.updraft.core.provider

import dev.updraft.core.driver.Frame
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.flow.toList
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer

/**
 * A throw-away TLS identity for `localhost` (test-tls.p12, generated with `keytool`, password `changeit`, valid for 100 years). It
 * is a test fixture: the production client trusts only the system trust anchors and never sees it.
 */
object TestTls {
    private val store: KeyStore = KeyStore.getInstance("PKCS12").also { ks ->
        TestTls::class.java.getResourceAsStream("/test-tls.p12")!!.use { ks.load(it, "changeit".toCharArray()) }
    }
    private val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).also { it.init(store, "changeit".toCharArray()) }
    private val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).also { it.init(store) }
    val serverContext: SSLContext = SSLContext.getInstance("TLS").also { it.init(kmf.keyManagers, null, null) }
    val clientContext: SSLContext = SSLContext.getInstance("TLS").also { it.init(null, tmf.trustManagers, null) }
    val trust: X509TrustManager = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    val override = TlsOverride(clientContext.socketFactory, trust)
}

/** A TLS MockWebServer plus a production-shaped client whose requests are redirected to it; `seen` holds the URLs the app asked for. */
class MockHosted : AutoCloseable {
    val server = MockWebServer().also { it.useHttps(TestTls.serverContext.socketFactory, false) ; it.start() }
    val seen = ArrayList<String>()
    private val redirect = Interceptor { chain ->
        val r = chain.request()
        seen.add(r.url.toString())
        val to = r.url.newBuilder().scheme("https").host("localhost").port(server.port).build()
        chain.proceed(r.newBuilder().url(to).build())
    }
    val client: OkHttpClient = HostedHttp.client(TestTls.override).newBuilder().addInterceptor(redirect).build()
    override fun close() { server.shutdown() }
}

fun sseOpenAi(vararg texts: String): String =
    texts.joinToString("") { "data: {\"choices\":[{\"delta\":{\"content\":${dev.updraft.core.text.jsonQuote(it)}}}]}\n\n" } + "data: [DONE]\n\n"

fun sseAnthropic(vararg texts: String): String =
    texts.joinToString("") { "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":${dev.updraft.core.text.jsonQuote(it)}}}\n\n" }

fun sseGemini(vararg texts: String): String =
    texts.joinToString("") { "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":${dev.updraft.core.text.jsonQuote(it)}}]}}]}\n\n" }

val REQ = ModelRequest("system prompt", listOf(Message("user", "hello")))

suspend fun ModelStream.text(req: ModelRequest = REQ): String = stream(req).toList().joinToString("")

val FRAME = Frame("data:image/png;base64,QUJD", "image/png")
