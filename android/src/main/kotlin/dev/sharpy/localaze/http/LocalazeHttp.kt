package dev.sharpy.localaze.http

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * One bounded GET over `HttpURLConnection`, shared by the Android transport and
 * the generator. The generator compiles this file in, as it does `Json.kt`, so
 * the rules below are tested once, on the JVM, by `./gradlew test`.
 *
 * Three bounds, each against a hostile or intercepted server:
 *
 * - **Redirects stay on one origin.** `HttpURLConnection` follows a redirect to
 *   another host and resends every header, the integration key included. Here
 *   a redirect is followed only to the same scheme, host and port; anything
 *   else fails the request.
 * - **The body is capped** at [MAX_BODY_BYTES], read in chunks and abandoned
 *   the moment it passes the cap, so an endless body cannot exhaust memory.
 * - **The timeout covers the whole request**, body included. A read timeout
 *   alone is per read, so a server trickling one byte a second never trips it.
 *   The request runs on a worker thread and the caller waits for it with the
 *   deadline; the worker also checks the deadline after every chunk, so it
 *   stops soon after the caller has given up on it. Disconnecting from another
 *   thread is not used, because the JDK's `disconnect()` waits on a lock the
 *   reading thread keeps re-taking.
 *
 * Never throws: every failure is a [HttpResult] carrying an error.
 */
internal object LocalazeHttp {

    /** 5 MiB. A catalog of several thousand keys is well under 1 MiB. */
    const val MAX_BODY_BYTES: Int = 5 * 1024 * 1024

    private const val MAX_REDIRECTS = 5

    private val workers: ExecutorService by lazy {
        Executors.newCachedThreadPool { task ->
            Thread(task, "localaze-http").apply { isDaemon = true }
        }
    }

    fun get(
        url: String,
        headers: Map<String, String>,
        timeoutMillis: Long,
        maxBytes: Int = MAX_BODY_BYTES,
    ): HttpResult {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        val timedOut = "timed out after ${timeoutMillis}ms"
        val request = try {
            workers.submit(Callable { fetch(url, headers, deadline, timedOut, maxBytes) })
        } catch (error: Throwable) {
            return HttpResult.failed(error.toString())
        }
        return try {
            request.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            request.cancel(true)
            HttpResult.failed(timedOut)
        } catch (error: Throwable) {
            request.cancel(true)
            HttpResult.failed((error.cause ?: error).toString())
        }
    }

    private fun remaining(deadline: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())

    private fun fetch(
        url: String,
        headers: Map<String, String>,
        deadline: Long,
        timedOut: String,
        maxBytes: Int,
    ): HttpResult {
        var target = try {
            URL(url)
        } catch (error: Exception) {
            return HttpResult.failed("not a URL: $url")
        }
        var redirects = 0

        while (true) {
            val remaining = remaining(deadline)
            if (remaining <= 0) return HttpResult.failed(timedOut)

            var connection: HttpURLConnection? = null
            try {
                val open = target.openConnection() as HttpURLConnection
                connection = open
                open.instanceFollowRedirects = false
                open.requestMethod = "GET"
                open.connectTimeout = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                open.readTimeout = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                headers.forEach { (name, value) -> open.setRequestProperty(name, value) }

                val status = open.responseCode
                val etag = open.getHeaderField("ETag")

                if (status in 300..399 && status != HttpURLConnection.HTTP_NOT_MODIFIED) {
                    val location = open.getHeaderField("Location")
                        ?: return HttpResult(status, null, etag, null)
                    val next = URL(target, location)
                    if (origin(next) != origin(target)) {
                        return HttpResult.failed(
                            "refused a redirect from ${origin(target)} to another origin, ${origin(next)}")
                    }
                    if (++redirects > MAX_REDIRECTS) {
                        return HttpResult.failed("more than $MAX_REDIRECTS redirects")
                    }
                    target = next
                    continue
                }

                // 304 carries no body, and reading one would block until the
                // timeout rather than returning the cheap answer the ETag bought.
                if (status == HttpURLConnection.HTTP_NOT_MODIFIED) {
                    return HttpResult(status, null, etag, null)
                }

                if (open.contentLengthLong > maxBytes) return HttpResult.failed(tooLarge(maxBytes))

                val stream = if (status in 200..299) open.inputStream else open.errorStream
                val body = if (stream == null) null else {
                    when (val read = stream.use { read(it, maxBytes, deadline) }) {
                        Read.TooLarge -> return HttpResult.failed(tooLarge(maxBytes))
                        Read.TimedOut -> return HttpResult.failed(timedOut)
                        is Read.Body -> read.text
                    }
                }
                return HttpResult(status, body, etag, null)
            } catch (error: Throwable) {
                return HttpResult.failed(if (remaining(deadline) <= 0) timedOut else error.toString())
            } finally {
                connection?.disconnect()
            }
        }
    }

    private sealed class Read {
        class Body(val text: String) : Read()
        object TooLarge : Read()
        object TimedOut : Read()
    }

    /**
     * The body as UTF-8, read until the end, the cap, or the deadline. UTF-8
     * explicitly: catalogs carry Cyrillic and Azerbaijani, and the platform
     * default is not guaranteed to be either.
     */
    private fun read(stream: InputStream, maxBytes: Int, deadline: Long): Read {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            if (out.size() + count > maxBytes) return Read.TooLarge
            if (remaining(deadline) <= 0 || Thread.currentThread().isInterrupted) return Read.TimedOut
            out.write(buffer, 0, count)
        }
        return Read.Body(out.toString("UTF-8"))
    }

    private fun tooLarge(maxBytes: Int): String =
        "the response body is larger than ${maxBytes / (1024 * 1024)} MiB"

    /** Scheme, host and effective port: what decides whether a redirect may be followed. */
    internal fun origin(url: URL): String {
        val port = if (url.port == -1) url.defaultPort else url.port
        return "${url.protocol.lowercase()}://${url.host.lowercase()}:$port"
    }
}

/** What came back, or why nothing did. */
internal class HttpResult(
    val status: Int,
    val body: String?,
    val etag: String?,
    val error: String?,
) {
    companion object {
        fun failed(error: String) = HttpResult(0, null, null, error)
    }
}
