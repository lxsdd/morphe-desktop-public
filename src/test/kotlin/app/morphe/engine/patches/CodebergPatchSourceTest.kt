package app.morphe.engine.patches

import app.morphe.engine.network.createCodebergHttpClient
import app.morphe.engine.network.createHttpClient
import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** No online requests, local owner data, cache mutation or signer enrollment. */
class CodebergPatchSourceTest {
    @Test
    fun `restricted client refuses redirects while existing client retains redirect behavior`() = runBlocking {
        // Loopback-only synthetic HTTP server; never connects to a real provider.
        val finalRequests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/initial") { exchange ->
            exchange.responseHeaders.add("Location", "/final")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/final") { exchange ->
            finalRequests.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/initial"
            createCodebergHttpClient().use { client ->
                assertEquals(HttpStatusCode.Found, client.get(url).status)
                assertEquals(0, finalRequests.get())
            }
            createHttpClient().use { client ->
                assertEquals(HttpStatusCode.OK, client.get(url).status)
                assertEquals(1, finalRequests.get())
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `only real Codeberg HTTPS release assets may be downloaded`() {
        assertTrue(isCodebergReleaseAssetUrl(
            "https://codeberg.org/owner/repo/releases/download/v1.0/patches.mpp"))
        assertTrue(isCodebergReleaseAssetUrl(
            "https://www.codeberg.org/owner/repo/releases/download/v1.0/patches.mpp"))
        for (invalid in listOf(
            "http://codeberg.org/owner/repo/releases/download/v1.0/patches.mpp",
            "https://codeberg.org.evil.invalid/owner/repo/patches.mpp",
            "https://evil.invalid/codeberg.org/owner/repo/patches.mpp",
            "https://evil.invalid@codeberg.org/owner/repo/patches.mpp",
            "https://codeberg.org:443/owner/repo/patches.mpp",
            "file:///tmp/patches.mpp",
            "https://github.com/owner/repo/releases/download/v1.0/patches.mpp",
            "https://codeberg.org",
            "not a url",
        )) assertFalse(isCodebergReleaseAssetUrl(invalid), invalid)
    }

    @Test
    fun `same repository slug never aliases Github Gitlab or pull request trust`() {
        val path = "owner/patches"
        val codeberg = PatchCache.cacheKey(PatchProvider.CODEBERG, path)
        assertTrue(codeberg.startsWith("@codeberg@"))
        assertNotEquals(codeberg, PatchCache.cacheKey(PatchProvider.GITHUB, path))
        assertNotEquals(codeberg, PatchCache.cacheKey(PatchProvider.GITLAB, path))
        assertNotEquals(codeberg, PatchCache.cacheKey(PatchProvider.GITHUB_PR, path, "7"))
    }
}
