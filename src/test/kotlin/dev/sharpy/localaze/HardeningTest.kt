package dev.sharpy.localaze

import dev.sharpy.localaze.fakes.FakeTransport
import dev.sharpy.localaze.fakes.Reported
import dev.sharpy.localaze.fakes.blocking
import dev.sharpy.localaze.fakes.ok
import dev.sharpy.localaze.fakes.runtimeFor
import dev.sharpy.localaze.fakes.versionBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a hostile or intercepted server, or a mistaken configuration, can do to
 * the runtime: each case returns rather than throws, and leaves the app on the
 * content it had.
 *
 * These follow the security scan of 2026-12-01. They sit beside the
 * conformance suite rather than in it until `contract/conformance.json` names
 * them.
 */
class HardeningTest {

    // L2 — the JSON reader's depth

    @Test
    fun deepNestingIsRefusedNotAStackOverflow() {
        // Deep enough to overflow an unbounded recursive reader many times over.
        val deep = "[".repeat(200_000) + "]".repeat(200_000)
        assertNull(Json.parse(deep))
        assertNull(Json.parse("{\"a\":".repeat(200_000) + "1" + "}".repeat(200_000)))
        assertNull(LocalazeCatalog.parse("{\"version\":\"1.0.1\",\"messages\":" + deep + "}"))
    }

    @Test
    fun nestingUpToTheCapStillParses() {
        val atCap = "[".repeat(Json.MAX_DEPTH) + "]".repeat(Json.MAX_DEPTH)
        assertNotNull(Json.parse(atCap))
        val overCap = "[".repeat(Json.MAX_DEPTH + 1) + "]".repeat(Json.MAX_DEPTH + 1)
        assertNull(Json.parse(overCap))
    }

    @Test
    fun aDeeplyNestedUpdateFailsAndKeepsContent() = blocking {
        val reported = Reported()
        val transport = FakeTransport(
            mutableMapOf(
                "/version" to ok(versionBody("1.0.1")),
                "/translations" to ok("[".repeat(200_000))))
        val runtime = runtimeFor(
            "ru",
            config = LocalazeConfig(
                apiKey = "k", applyImmediately = true,
                onDiagnostic = reported.callback, transport = transport))

        val status = runtime.update()

        assertEquals(LocalazeFetchOutcome.FAILED, status.outcome)
        assertEquals("Выход", runtime.render("auth.sign_out"))
        assertTrue(reported.mentions("no readable messages"), "${reported.messages}")
    }

    // L7 — https only, except a local stub

    @Test
    fun onlyHttpsOrALocalStubIsAccepted() {
        for (good in listOf(
            "https://localaze.com", "HTTPS://localaze.com/", "https://staging.example.org:8443/base",
            "http://localhost:8787", "http://127.0.0.1", "http://[::1]:8080", "http://10.0.2.2:8787",
            "http://LOCALHOST")) {
            assertNull(LocalazeBaseUrl.problem(good), good)
        }
        for (bad in listOf(
            "http://localaze.com", "http://10.0.2.3", "http://localhost.evil.com", "ftp://localaze.com",
            "localaze.com", "", "https://", "not a url")) {
            assertNotNull(LocalazeBaseUrl.problem(bad), bad)
        }
    }

    @Test
    fun anHttpBaseUrlIsAConfigurationErrorAndSendsNothing() = blocking {
        val reported = Reported()
        val transport = FakeTransport(
            mutableMapOf(
                "/version" to ok(versionBody("1.0.1")),
                "/translations" to ok(dev.sharpy.localaze.fakes.fixture("updates/patch-1.0.1-ru.json"))))
        val runtime = runtimeFor(
            "ru",
            config = LocalazeConfig(
                apiKey = "secret-key", baseUrl = "http://localaze.com", applyImmediately = true,
                onDiagnostic = reported.callback, transport = transport))

        val status = runtime.update()

        assertEquals(LocalazeFetchOutcome.FAILED, status.outcome)
        assertTrue(status.detail!!.contains("must use https"), status.detail)
        assertTrue(transport.urls.isEmpty(), "the key must never be sent: ${transport.urls}")
        assertTrue(reported.mentions("must use https"), "${reported.messages}")
        assertEquals("Выход", runtime.render("auth.sign_out"))
    }

    @Test
    fun aLocalStubOverHttpStillWorks() = blocking {
        val transport = FakeTransport(
            mutableMapOf(
                "/version" to ok(versionBody("1.0.1")),
                "/translations" to ok(dev.sharpy.localaze.fakes.fixture("updates/patch-1.0.1-ru.json"))))
        val runtime = runtimeFor(
            "ru",
            config = LocalazeConfig(
                apiKey = "k", baseUrl = "http://10.0.2.2:8787", applyImmediately = true,
                transport = transport))

        assertEquals(LocalazeFetchOutcome.APPLIED, runtime.update().outcome)
    }

    // L4 — the catalog applied is the version the policy accepted

    @Test
    fun theCatalogIsFetchedPinnedToTheAcceptedVersion() = blocking {
        val transport = FakeTransport(
            mutableMapOf(
                "/version" to ok(versionBody("1.0.1")),
                "/translations" to ok(dev.sharpy.localaze.fakes.fixture("updates/patch-1.0.1-ru.json"))))
        val runtime = runtimeFor(
            "ru", config = LocalazeConfig(apiKey = "k", applyImmediately = true, transport = transport))

        assertEquals(LocalazeFetchOutcome.APPLIED, runtime.update().outcome)
        val catalogUrl = transport.urls.single { it.contains("/translations/") }
        assertTrue(catalogUrl.endsWith("/api/v1/read/translations/ru?format=resolved&version=1.0.1"), catalogUrl)
    }

    @Test
    fun aCatalogOfAnotherVersionIsRefused() = blocking {
        // /version offers a patch the policy accepts; the catalog that comes
        // back is a major, which no policy accepts.
        val reported = Reported()
        val storage = dev.sharpy.localaze.fakes.FakeStorage()
        val transport = FakeTransport(
            mutableMapOf(
                "/version" to ok(versionBody("1.0.1")),
                "/translations" to ok(dev.sharpy.localaze.fakes.catalogSaying("swapped", "2.0.0"))))
        val runtime = runtimeFor(
            "ru",
            config = LocalazeConfig(
                apiKey = "k", applyImmediately = true, onDiagnostic = reported.callback,
                transport = transport, storage = storage))

        val status = runtime.update()

        assertEquals(LocalazeFetchOutcome.FAILED, status.outcome)
        assertTrue(status.detail!!.contains("version 2.0.0, not the 1.0.1"), status.detail)
        assertEquals("Выход", runtime.render("auth.sign_out"))
        assertEquals("1.0.0", runtime.version)
        assertEquals(0, storage.writes, "a refused catalog leaves no trace")
    }

    @Test
    fun aCatalogWithNoVersionIsRefused() = blocking {
        val transport = FakeTransport(
            mutableMapOf(
                "/version" to ok(versionBody("1.0.1")),
                "/translations" to ok(
                    dev.sharpy.localaze.fakes.catalogSaying("unversioned", "1.0.1")
                        .replace("\"version\":\"1.0.1\",", ""))))
        val runtime = runtimeFor(
            "ru", config = LocalazeConfig(apiKey = "k", applyImmediately = true, transport = transport))

        assertEquals(LocalazeFetchOutcome.FAILED, runtime.update().outcome)
        assertEquals("Выход", runtime.render("auth.sign_out"))
    }

    // L5 — the cache is namespaced by base URL and key

    /** Storage keyed like a real one, so entries under different keys are separate. */
    private class KeyedStorage : LocalazeStorage {
        val entries = LinkedHashMap<String, String>()
        override suspend fun readAsset(language: String): String? = null
        override suspend fun readCache(key: String): String? = entries[key]
        override suspend fun writeCache(key: String, body: String): Boolean {
            entries[key] = body
            return true
        }
    }

    @Test
    fun theCacheKeyIsAHashOfBaseUrlAndKeyThenTheLanguage() {
        // printf 'https://localaze.com\nk' | shasum -a 256 — worked out
        // outside the code, so the formula is pinned and every SDK can be
        // checked against the same value.
        assertEquals("53f04309d977db37-ru", localazeCacheKey(LocalazeConfig(apiKey = "k"), "ru"))
        assertTrue(
            localazeCacheKey(LocalazeConfig(apiKey = "k"), "ru") !=
                localazeCacheKey(LocalazeConfig(apiKey = "k", baseUrl = "https://staging.localaze.com"), "ru"))
        assertTrue(
            localazeCacheKey(LocalazeConfig(apiKey = "staging"), "ru") !=
                localazeCacheKey(LocalazeConfig(apiKey = "production"), "ru"))
    }

    @Test
    fun aCatalogCachedUnderOneKeyIsNotReadUnderAnother() = blocking {
        val storage = KeyedStorage()
        val transport = FakeTransport(
            mutableMapOf(
                "/version" to ok(versionBody("1.0.1")),
                "/translations" to ok(dev.sharpy.localaze.fakes.catalogSaying("from-staging", "1.0.1"))))
        val staging = runtimeFor(
            "ru",
            config = LocalazeConfig(apiKey = "staging-key", transport = transport, storage = storage),
            compiledIn = dev.sharpy.localaze.fakes.catalogSaying("compiled", "1.0.0"))
        assertEquals(LocalazeFetchOutcome.APPLIED, staging.update().outcome)
        assertEquals(1, storage.entries.size)

        val production = runtimeFor(
            "ru",
            config = LocalazeConfig(apiKey = "production-key", storage = storage),
            compiledIn = dev.sharpy.localaze.fakes.catalogSaying("compiled", "1.0.0"))
        production.load()
        assertEquals("compiled", production.render("auth.sign_out"))

        val stagingAgain = runtimeFor(
            "ru",
            config = LocalazeConfig(apiKey = "staging-key", storage = storage),
            compiledIn = dev.sharpy.localaze.fakes.catalogSaying("compiled", "1.0.0"))
        stagingAgain.load()
        assertEquals("from-staging", stagingAgain.render("auth.sign_out"))
    }

    @Test
    fun anEntryUnderTheBareLanguageIsIgnored() = blocking {
        val storage = KeyedStorage()
        storage.entries["ru"] = dev.sharpy.localaze.fakes.catalogSaying("from-an-older-sdk", "1.0.1")
        val runtime = runtimeFor(
            "ru",
            config = LocalazeConfig(apiKey = "k", storage = storage),
            compiledIn = dev.sharpy.localaze.fakes.catalogSaying("compiled", "1.0.0"))
        runtime.load()
        assertEquals("compiled", runtime.render("auth.sign_out"))
    }

    // L6 — a newer bundled catalog beats an older cache

    @Test
    fun aCacheOlderThanTheBundleIsDropped() = blocking {
        val reported = Reported()
        val storage = dev.sharpy.localaze.fakes.FakeStorage(
            asset = dev.sharpy.localaze.fakes.catalogSaying("from-bundled", "1.2.0"),
            cache = dev.sharpy.localaze.fakes.catalogSaying("from-old-cache", "1.1.3"))
        val runtime = runtimeFor(
            "ru",
            config = LocalazeConfig(apiKey = "k", onDiagnostic = reported.callback, storage = storage),
            compiledIn = dev.sharpy.localaze.fakes.catalogSaying("compiled", "1.2.0"))

        runtime.load()

        assertEquals("from-bundled", runtime.render("auth.sign_out"))
        assertEquals("1.2.0", runtime.version)
        assertTrue(reported.mentions("older than the bundled 1.2.0"), "${reported.messages}")
    }

    @Test
    fun aCacheOlderThanTheCompiledInCopyIsDroppedWhenNoBundleIsFound() = blocking {
        val storage = dev.sharpy.localaze.fakes.FakeStorage(
            cache = dev.sharpy.localaze.fakes.catalogSaying("from-old-cache", "1.1.3"))
        val runtime = runtimeFor(
            "ru",
            config = LocalazeConfig(apiKey = "k", storage = storage),
            compiledIn = dev.sharpy.localaze.fakes.catalogSaying("compiled", "1.2.0"))

        runtime.load()

        assertEquals("compiled", runtime.render("auth.sign_out"))
    }

    @Test
    fun aCacheAtOrAboveTheBundleIsKept() = blocking {
        for (version in listOf("1.2.0", "1.2.1", "1.10.0")) {
            val storage = dev.sharpy.localaze.fakes.FakeStorage(
                asset = dev.sharpy.localaze.fakes.catalogSaying("from-bundled", "1.2.0"),
                cache = dev.sharpy.localaze.fakes.catalogSaying("from-cache", version))
            val runtime = runtimeFor(
                "ru",
                config = LocalazeConfig(apiKey = "k", storage = storage),
                compiledIn = dev.sharpy.localaze.fakes.catalogSaying("compiled", "1.2.0"))

            runtime.load()

            assertEquals("from-cache", runtime.render("auth.sign_out"), version)
        }
    }

    // I10 — the key never reaches a log through toString

    @Test
    fun configToStringMasksTheKey() {
        val config = LocalazeConfig(apiKey = "lz_live_0123456789abcdef", baseUrl = "https://example.org")
        val text = config.toString()
        assertTrue("lz_live" !in text && "0123456789abcdef" !in text, text)
        assertTrue(text.contains("apiKey=***"), text)
        assertTrue(text.contains("baseUrl=https://example.org"), text)
        assertEquals("lz_live_0123456789abcdef", config.apiKey)
        assertEquals(config, config.copy())
    }
}
