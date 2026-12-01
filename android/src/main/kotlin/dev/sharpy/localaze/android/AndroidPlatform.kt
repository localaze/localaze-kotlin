package dev.sharpy.localaze.android

import android.content.Context
import dev.sharpy.localaze.LocalazeResponse
import dev.sharpy.localaze.LocalazeStorage
import dev.sharpy.localaze.LocalazeTransport
import dev.sharpy.localaze.http.LocalazeHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The Android side of the SDK: the two seams the pure-Kotlin core leaves open.
 *
 * Everything that decides *what* happens — policy, the signature check,
 * rendering, resolution order — is in `localaze-kotlin` and has no Android
 * dependency, which is what lets its 58-test conformance suite run on the JVM
 * in milliseconds. This module only supplies *how* bytes move, and it is
 * deliberately small enough to read in one sitting.
 *
 * Nothing here throws, in keeping with the rest of the SDK.
 */

/**
 * A transport over `HttpURLConnection`.
 *
 * `HttpURLConnection` rather than OkHttp on purpose: OkHttp would be a
 * dependency every consuming app carries and keeps in step, and an app that
 * already has it can supply its own transport in three lines. This is the
 * floor, not the recommendation.
 */
class AndroidTransport(
    private val timeoutMillis: Int = 10_000,
) : LocalazeTransport {

    /**
     * Returns a failed response rather than throwing, whatever goes wrong.
     *
     * A caller that has to wrap every call in a try/catch has an interface that
     * lied to it, and this one promises not to throw. [timeoutMillis] covers
     * the whole request, body included; the body is capped at 5 MiB, and a
     * redirect to another origin fails rather than carrying the key there
     * (see `LocalazeHttp`).
     */
    override suspend fun get(
        url: String,
        headers: Map<String, String>,
    ): LocalazeResponse = withContext(Dispatchers.IO) {
        try {
            val result = LocalazeHttp.get(url, headers, timeoutMillis.toLong())
            val error = result.error
            if (error != null) LocalazeResponse.failed(error)
            else LocalazeResponse(status = result.status, body = result.body, etag = result.etag)
        } catch (error: Throwable) {
            LocalazeResponse.failed(error.toString())
        }
    }
}

/**
 * Catalogs from `assets/` and a cache under `filesDir`.
 *
 * Unlike the Dart package, persistence is on by default: Android can find a
 * writable directory without an extra dependency. Behaviour given the same
 * configuration is identical across platforms; only the default differs.
 *
 * Note what this does **not** do: it never reads `strings.xml`. `LZ-57` decides
 * the SDK bypasses Android string resources, because routing through them would
 * make Android the one platform whose plural handling is the system's rather
 * than the generated rules', and resources cannot be replaced over the air.
 */
class AndroidStorage(
    context: Context,
    private val assetDirectory: String = "localaze",
    cacheDirectory: File? = null,
) : LocalazeStorage {

    // The application context, not the one passed in: an Activity held here
    // would leak for as long as the SDK lives.
    private val assets = context.applicationContext.assets

    private val cache: File =
        cacheDirectory ?: File(context.applicationContext.filesDir, "localaze")

    override suspend fun readAsset(language: String): String? =
        withContext(Dispatchers.IO) {
            try {
                assets.open("$assetDirectory/$language.json")
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
            } catch (_: Throwable) {
                // A missing asset is expected rather than exceptional — the
                // compiled-in copy sits behind it, which is what makes the
                // asset path safe to configure.
                null
            }
        }

    override suspend fun readCache(key: String): String? =
        withContext(Dispatchers.IO) {
            try {
                File(cache, "$key.json").takeIf { it.exists() }
                    ?.readText(Charsets.UTF_8)
            } catch (_: Throwable) {
                null
            }
        }

    override suspend fun writeCache(key: String, body: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                if (!cache.exists()) cache.mkdirs()
                File(cache, "$key.json").writeText(body, Charsets.UTF_8)
                // The entry an older SDK wrote under the bare language is
                // never read again; removing it costs one call.
                namespaced.matchEntire(key)?.let { File(cache, "${it.groupValues[1]}.json").delete() }
                true
            } catch (_: Throwable) {
                // Reported by the updater, which knows whether it mattered.
                false
            }
        }

    private val namespaced = Regex("^[0-9a-f]{16}-(.+)$")
}
