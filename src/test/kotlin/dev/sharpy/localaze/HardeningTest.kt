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
}
