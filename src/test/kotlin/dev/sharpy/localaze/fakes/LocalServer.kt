package dev.sharpy.localaze.fakes

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.sharpy.localaze.LocalazeResponse
import dev.sharpy.localaze.LocalazeTransport
import dev.sharpy.localaze.http.LocalazeHttp
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * The default transport's HTTP, for the conformance cases that need a real
 * connection: a cross-origin redirect and an oversized body.
 *
 * `AndroidTransport` is `LocalazeHttp` on `Dispatchers.IO`, mapped to a
 * [LocalazeResponse] exactly as here. The Android half cannot be built without
 * an Android SDK, so the test sources compile `LocalazeHttp` in directly (see
 * `build.gradle.kts` and `verify.sh`) and this stands in for the dispatcher.
 */
class DefaultHttpTransport(private val timeoutMillis: Long = 10_000) : LocalazeTransport {
    override suspend fun get(url: String, headers: Map<String, String>): LocalazeResponse {
        val result = LocalazeHttp.get(url, headers, timeoutMillis)
        val error = result.error
        return if (error != null) LocalazeResponse.failed(error)
        else LocalazeResponse(status = result.status, body = result.body, etag = result.etag)
    }
}

/** Requests one [localServer] received, by path, with the key header if any. */
class Hits {
    val paths = ArrayList<String>()
    val keys = ArrayList<String?>()
    val count: Int get() = synchronized(this) { paths.size }
}

/**
 * Runs [block] with local servers that are always stopped afterwards.
 *
 * `ConformanceRunner` calls no `@AfterTest`, so a test cleans up after itself.
 */
fun <T> withServers(block: (start: (handler: (HttpExchange) -> Unit) -> Pair<Int, Hits>) -> T): T {
    val servers = ArrayList<HttpServer>()
    try {
        return block { handler ->
            val hits = Hits()
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext("/") { exchange ->
                synchronized(hits) {
                    hits.paths.add(exchange.requestURI.toString())
                    hits.keys.add(exchange.requestHeaders.getFirst("X-Localaze-Key"))
                }
                try {
                    handler(exchange)
                } catch (_: Exception) {
                    // The client hung up, which is what some cases are about.
                } finally {
                    exchange.close()
                }
            }
            server.executor = Executors.newCachedThreadPool()
            server.start()
            servers.add(server)
            server.address.port to hits
        }
    } finally {
        servers.forEach { it.stop(0) }
    }
}

/** Sends [status] with [body], declaring its length. */
fun HttpExchange.reply(status: Int, body: String, headers: Map<String, String> = emptyMap()) {
    headers.forEach { (name, value) -> responseHeaders.add(name, value) }
    val bytes = body.toByteArray()
    sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
    if (bytes.isNotEmpty()) responseBody.use { it.write(bytes) }
}
