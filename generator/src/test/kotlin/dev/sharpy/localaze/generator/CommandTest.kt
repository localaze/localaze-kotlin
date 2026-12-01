package dev.sharpy.localaze.generator

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `localaze-generator.jar` as a build runs it: a real process, real files. */
class CommandTest {

    private lateinit var directory: File

    @BeforeTest
    fun setUp() {
        directory = Files.createTempDirectory("localaze-gen-").toFile()
    }

    @AfterTest
    fun tearDown() {
        directory.deleteRecursively()
    }

    private class Result(val status: Int, val stdout: String, val stderr: String)

    private fun generate(vararg arguments: String): Result = generateWith(emptyMap(), *arguments)

    private fun generateWith(environment: Map<String, String>, vararg arguments: String): Result {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val builder = ProcessBuilder(listOf(java, "-jar", System.getProperty("localaze.generatorJar")) + arguments)
        builder.environment().remove("LOCALAZE_KEY")
        builder.environment().putAll(environment)
        val process = builder.start()
        val stdout = process.inputStream.bufferedReader().readText()
        val stderr = process.errorStream.bufferedReader().readText()
        return Result(process.waitFor(), stdout, stderr)
    }

    private fun outputs(): Array<String> = arrayOf(
        "--package", "dev.sharpy.localaze.golden",
        "--out", File(directory, "src/Localaze.g.kt").path,
        "--assets", File(directory, "assets/localaze").path,
    )

    @Test
    fun writesTheGoldenSourceAndEveryCatalog() {
        val result = generate(
            "--manifest", File(fixtures, "manifest.json").path,
            "--catalogs", File(fixtures, "catalogs").path, *outputs())

        assertEquals(0, result.status, result.stderr)
        assertEquals(golden.readText(), File(directory, "src/Localaze.g.kt").readText())
        for (language in listOf("az", "ru")) {
            assertTrue(File(fixtures, "catalogs/$language.json").readBytes()
                .contentEquals(File(directory, "assets/localaze/$language.json").readBytes()))
        }
    }

    @Test
    fun aFailureExitsOneNamesTheProblemAndWritesNothing() {
        val onlyAz = File(directory, "only-az").apply { mkdirs() }
        File(fixtures, "catalogs/az.json").copyTo(File(onlyAz, "az.json"))

        val result = generate(
            "--manifest", File(fixtures, "manifest.json").path, "--catalogs", onlyAz.path, *outputs())

        assertEquals(1, result.status)
        assertTrue(result.stderr.contains("No catalog for language \"ru\"."))
        assertFalse(File(directory, "src").exists())
        assertFalse(File(directory, "assets").exists())
    }

    @Test
    fun aUsageErrorExits64() {
        val result = generate("--nonsense")
        assertEquals(64, result.status)
        assertTrue(result.stderr.contains("Unknown option \"--nonsense\""))
    }

    @Test
    fun aMissingPackageIsAUsageError() {
        val result = generate("--manifest", "m", "--catalogs", "c")
        assertEquals(64, result.status)
        assertTrue(result.stderr.contains("--package is required"))
    }

    @Test
    fun anUnreachableServerIsAFailureNotACrash() {
        val result = generate("--key", "k", "--base-url", "http://127.0.0.1:9", *outputs())
        assertEquals(1, result.status)
        assertTrue(result.stderr.contains("Could not reach http://127.0.0.1:9"), result.stderr)
    }

    // ── Online, against an in-process server ─────────────────────────────────

    private val requests = mutableListOf<String>()
    private var manifestStatus = 200

    private fun serve(block: (port: Int) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            synchronized(requests) { requests.add(exchange.requestURI.toString()) }
            val (status, body) = when {
                exchange.requestHeaders.getFirst("X-Localaze-Key") != "good-key" ->
                    401 to "{\"detail\":\"A valid key is required.\"}"
                exchange.requestURI.path == "/api/v1/read/manifest" ->
                    if (manifestStatus == 200) 200 to fixture("manifest.json")
                    else manifestStatus to "{\"detail\":\"Release 1.0.0 cannot back generated code.\"," +
                        "\"gaps\":[\"inbox.unread is missing in az\"]}"
                else -> 200 to fixture("catalogs/${exchange.requestURI.path.substringAfterLast('/')}.json")
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            block(server.address.port)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun fetchesTheManifestThenCatalogsPinnedToItsVersion() = serve { port ->
        val result = generate("--key", "good-key", "--base-url", "http://127.0.0.1:$port", *outputs())

        assertEquals(0, result.status, result.stderr)
        assertEquals(golden.readText(), File(directory, "src/Localaze.g.kt").readText())
        assertEquals(listOf(
            "/api/v1/read/manifest?strict=true",
            "/api/v1/read/translations/az?format=resolved&version=1.0.0",
            "/api/v1/read/translations/ru?format=resolved&version=1.0.0",
        ), requests)
    }

    @Test
    fun aWrongKeySaysSo() = serve { port ->
        val result = generate("--key", "wrong-key", "--base-url", "http://127.0.0.1:$port", *outputs())
        assertEquals(1, result.status)
        assertTrue(result.stderr.contains("returned 401"))
        assertTrue(result.stderr.contains("Check the integration key."))
    }

    @Test
    fun aRefusedReleasePrintsEveryGapTheServerNamed() = serve { port ->
        manifestStatus = 422
        val result = generate("--key", "good-key", "--base-url", "http://127.0.0.1:$port", *outputs())
        assertEquals(1, result.status)
        assertTrue(result.stderr.contains("returned 422"))
        assertTrue(result.stderr.contains("inbox.unread is missing in az"))
        assertFalse(File(directory, "src").exists())
    }

    @Test
    fun keyFromEnv() {
        // LOCALAZE_KEY alone: the server, which takes only good-key, serves it.
        serve { port ->
            val result = generateWith(
                mapOf("LOCALAZE_KEY" to "good-key"), "--base-url", "http://127.0.0.1:$port", *outputs())
            assertEquals(0, result.status, result.stderr)
            assertEquals(golden.readText(), File(directory, "src/Localaze.g.kt").readText())
        }
        // Both: --key's value is the one sent, so the server refuses it.
        directory.deleteRecursively()
        serve { port ->
            val result = generateWith(
                mapOf("LOCALAZE_KEY" to "good-key"),
                "--key", "wrong-key", "--base-url", "http://127.0.0.1:$port", *outputs())
            assertEquals(1, result.status)
            assertTrue(result.stderr.contains("returned 401"), result.stderr)
        }
    }

    @Test
    fun withNeitherKeyItIsAUsageError() {
        val result = generate(*outputs())
        assertEquals(64, result.status)
        assertTrue(result.stderr.contains("LOCALAZE_KEY or --key is required"), result.stderr)
    }

    @Test
    fun httpBaseUrlRefused() {
        val result = generate("--key", "k", "--base-url", "http://example.com", *outputs())
        assertEquals(1, result.status)
        assertTrue(result.stderr.contains("\"http://example.com\" must use https"), result.stderr)
        assertFalse(result.stderr.contains("Could not reach"), result.stderr)
        assertFalse(File(directory, "src").exists())

        // A local host is accepted: nothing listens on port 9, so it gets as
        // far as trying to connect.
        val local = generate("--key", "k", "--base-url", "http://localhost:9", *outputs())
        assertEquals(1, local.status)
        assertFalse(local.stderr.contains("must use https"), local.stderr)
        assertTrue(local.stderr.contains("Could not reach http://localhost:9"), local.stderr)
    }

    @Test
    fun pathTraversal() {
        // A manifest naming "../../package", with a catalog where that name
        // resolves from the catalogs directory.
        val catalogs = File(directory, "in/a/catalogs").apply { mkdirs() }
        File(fixtures, "catalogs/az.json").copyTo(File(catalogs, "az.json"))
        File(fixtures, "catalogs/ru.json").copyTo(File(catalogs, "ru.json"))
        File(fixtures, "catalogs/ru.json").copyTo(File(directory, "in/package.json"))
        val manifest = File(directory, "in/manifest.json")
        manifest.writeText(
            File(fixtures, "manifest.json").readText()
                .replace("\"languages\": [\"az\", \"ru\"]", "\"languages\": [\"az\", \"ru\", \"../../package\"]"))
        assertTrue(manifest.readText().contains("../../package"), "the fixture's languages line moved")
        val before = directory.walk().map { it.path }.toSet()

        val result = generate("--manifest", manifest.path, "--catalogs", catalogs.path, *outputs())

        assertEquals(1, result.status)
        assertTrue(result.stderr.contains("Language \"../../package\""), result.stderr)
        assertEquals(before, directory.walk().map { it.path }.toSet(), "nothing written anywhere")
    }
}
