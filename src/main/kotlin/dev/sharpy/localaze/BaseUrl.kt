package dev.sharpy.localaze

import java.net.URI

/**
 * Which base URLs the integration key may be sent to.
 *
 * The key travels in a header on every request, and the catalogs it fetches
 * become the text an app shows. Over plain `http` anyone on the network path
 * reads the one and rewrites the other, so only `https` is accepted — except
 * for the hosts a developer runs a local stub on: `localhost`, `127.0.0.1`,
 * `::1`, and `10.0.2.2`, which is the host machine as the Android emulator
 * sees it.
 *
 * Pure: it parses a string and touches no network. The generator compiles this
 * file in, as it does `Json.kt`, so the runtime and the generator refuse the
 * same URLs.
 */
internal object LocalazeBaseUrl {

    private val loopback = setOf("localhost", "127.0.0.1", "::1", "10.0.2.2")

    /** Null when [baseUrl] may be used, otherwise why not. */
    fun problem(baseUrl: String): String? {
        val uri = try {
            URI(baseUrl)
        } catch (_: Exception) {
            return "baseUrl \"$baseUrl\" is not a URL"
        }
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]")
        if (host.isNullOrEmpty() || (scheme != "https" && scheme != "http")) {
            return "baseUrl \"$baseUrl\" is not an http or https URL"
        }
        if (scheme == "http" && host !in loopback) {
            return "baseUrl \"$baseUrl\" must use https; plain http is allowed only for " +
                "localhost, 127.0.0.1, ::1 and 10.0.2.2"
        }
        return null
    }
}
