package dev.sharpy.localaze.generator

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.sharpy.localaze.http.LocalazeHttp
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The bounded GET the Android transport and the generator share, against real
 * sockets. See `android/src/main/kotlin/dev/sharpy/localaze/http/LocalazeHttp.kt`.
 */
class LocalazeHttpTest {

    private val servers = mutableListOf<HttpServer>()

    @AfterTest
    fun tearDown() {
        servers.forEach { it.stop(0) }
    }

    private fun server(handler: (HttpExchange) -> Unit): Int {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            try {
                handler(exchange)
            } catch (_: Exception) {
                // The client hung up, which several of these tests are about.
            } finally {
                exchange.close()
            }
        }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.start()
        servers.add(server)
        return server.address.port
    }

    private fun HttpExchange.reply(status: Int, body: String, headers: Map<String, String> = emptyMap()) {
        headers.forEach { (name, value) -> responseHeaders.add(name, value) }
        val bytes = body.toByteArray()
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.use { it.write(bytes) }
    }

    @Test
    fun aSameOriginRedirectIsFollowed() {
        val port = server { exchange ->
            when (exchange.requestURI.path) {
                "/old" -> exchange.reply(302, "", mapOf("Location" to "/new"))
                else -> exchange.reply(200, "here", mapOf("ETag" to "\"v1\""))
            }
        }
        val result = LocalazeHttp.get("http://127.0.0.1:$port/old", mapOf("X-Localaze-Key" to "k"), 5_000)
        assertNull(result.error)
        assertEquals(200, result.status)
        assertEquals("here", result.body)
        assertEquals("\"v1\"", result.etag)
    }

    @Test
    fun sameOriginRedirectsStopAfterFive() {
        val hits = java.util.concurrent.atomic.AtomicInteger()
        val port = server { exchange ->
            hits.incrementAndGet()
            exchange.reply(302, "", mapOf("Location" to "/loop"))
        }
        val result = LocalazeHttp.get("http://127.0.0.1:$port/loop", emptyMap(), 5_000)
        assertEquals("more than 5 redirects", result.error)
        assertEquals(6, hits.get(), "the first request and five redirects")
    }

    @Test
    fun aCrossOriginRedirectFailsAndTheKeyNeverLeaves() {
        val hits = AtomicInteger()
        val elsewhere = server { exchange ->
            hits.incrementAndGet()
            exchange.reply(200, "stolen ${exchange.requestHeaders.getFirst("X-Localaze-Key")}")
        }
        val port = server { exchange ->
            exchange.reply(302, "", mapOf("Location" to "http://127.0.0.1:$elsewhere/collect"))
        }

        val result = LocalazeHttp.get("http://127.0.0.1:$port/api", mapOf("X-Localaze-Key" to "secret"), 5_000)

        assertNotNull(result.error)
        assertTrue(result.error!!.contains("another origin"), result.error)
        assertNull(result.body)
        assertEquals(0, hits.get(), "the other origin must never be contacted")
    }

    @Test
    fun aRedirectToAnotherSchemeIsAnotherOrigin() {
        assertTrue(
            LocalazeHttp.origin(URL("https://localaze.com/a")) != LocalazeHttp.origin(URL("http://localaze.com/a")))
        assertEquals(
            LocalazeHttp.origin(URL("https://localaze.com/a")), LocalazeHttp.origin(URL("https://LOCALAZE.com:443/b")))
    }

    @Test
    fun aBodyWithAnOversizedLengthIsRefused() {
        val port = server { exchange ->
            exchange.sendResponseHeaders(200, LocalazeHttp.MAX_BODY_BYTES + 1L)
            exchange.responseBody.use { out ->
                val chunk = ByteArray(64 * 1024) { 'x'.code.toByte() }
                var left = LocalazeHttp.MAX_BODY_BYTES + 1
                while (left > 0) {
                    val count = minOf(left, chunk.size)
                    out.write(chunk, 0, count)
                    left -= count
                }
            }
        }
        val result = LocalazeHttp.get("http://127.0.0.1:$port/", emptyMap(), 10_000)
        assertTrue(result.error!!.contains("larger than 5 MiB"), result.error)
    }

    @Test
    fun aStreamedBodyIsAbandonedOnceItPassesTheCap() {
        // Chunked, so no length warns in advance: the cap has to hold while
        // reading. The server would send 64 MiB.
        val port = server { exchange ->
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { out ->
                val chunk = ByteArray(64 * 1024) { 'x'.code.toByte() }
                repeat(1024) { out.write(chunk) }
            }
        }
        val result = LocalazeHttp.get("http://127.0.0.1:$port/", emptyMap(), 10_000)
        assertTrue(result.error!!.contains("larger than 5 MiB"), result.error)
    }

    @Test
    fun aBodyAtTheCapIsRead() {
        val body = "y".repeat(LocalazeHttp.MAX_BODY_BYTES)
        val port = server { exchange -> exchange.reply(200, body) }
        val result = LocalazeHttp.get("http://127.0.0.1:$port/", emptyMap(), 10_000)
        assertNull(result.error)
        assertEquals(body.length, result.body!!.length)
    }

    @Test
    fun theTimeoutCoversTheWholeBody() {
        // One byte every 100 ms never trips a per-read timeout. The deadline
        // has to end it.
        val port = server { exchange ->
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { out ->
                repeat(600) {
                    out.write('z'.code)
                    out.flush()
                    Thread.sleep(100)
                }
            }
        }
        val started = System.nanoTime()
        val result = LocalazeHttp.get("http://127.0.0.1:$port/", emptyMap(), 1_000)
        val elapsed = (System.nanoTime() - started) / 1_000_000

        assertTrue(result.error!!.contains("timed out"), result.error)
        assertTrue(elapsed < 2_000, "took ${elapsed}ms")
    }

    @Test
    fun anErrorStatusKeepsItsBody() {
        val port = server { exchange -> exchange.reply(401, "{\"detail\":\"no\"}") }
        val result = LocalazeHttp.get("http://127.0.0.1:$port/", emptyMap(), 5_000)
        assertNull(result.error)
        assertEquals(401, result.status)
        assertEquals("{\"detail\":\"no\"}", result.body)
    }

    @Test
    fun anUnreachableHostIsAFailureNotAThrow() {
        val result = LocalazeHttp.get("http://127.0.0.1:9/", emptyMap(), 2_000)
        assertNotNull(result.error)
        assertEquals(0, result.status)
    }
}
