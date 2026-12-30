package com.almog.spotifytablet

import okhttp3.Call
import okhttp3.Callback
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Executor

class PlaybackPollTest {
    private class Pending(private val request: Request) : Call {
        lateinit var callback: Callback
        private var cancelled = false
        override fun request() = request
        override fun execute(): Response = error("only async calls expected")
        override fun enqueue(responseCallback: Callback) { callback = responseCallback }
        override fun cancel() { cancelled = true }
        override fun isCanceled() = cancelled
        override fun isExecuted() = ::callback.isInitialized
        override fun clone() = Pending(request)
        override fun timeout() = Timeout.NONE
        fun reply(body: String, status: Int = 200, retry: String? = null) {
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture").body(body.toResponseBody())
            if (retry != null) response.header("Retry-After", retry)
            callback.onResponse(this, response.build())
        }
    }

    private val calls = mutableListOf<Pending>()
    private val http = Call.Factory { request -> Pending(request).also { calls.add(it) } }
    private val delivered = mutableListOf<PlaybackPoll>()
    private var selections = 0
    private var saved = 0
    private val session = """[{"Id":"session","PlayState":{"IsPaused":false}}]"""
    private val main = Executor { it.run() }
    private var now = 0L
    private val cooldown = PlaybackPoll.Backoff({ now }, 60_000L)

    @Test fun resumingProgressProjectsFromTheOriginalSpotifySample() {
        assertEquals(45_000, PerformancePolicy.playbackPosition(15_000, 1000, 31_000, 1f, 90_000, true))
        assertEquals(15_000, PerformancePolicy.playbackPosition(15_000, 1000, 31_000, 1f, 90_000, false))
        assertEquals(60_000, PerformancePolicy.playbackPosition(15_000, 1000, 31_000, 1.5f, 90_000, true))
        assertEquals(90_000, PerformancePolicy.playbackPosition(15_000, 1000, 91_000, 1f, 90_000, true))
    }
    private fun start(source: String = "auto", server: String = "https://example.invalid/") =
        PlaybackPoll(http, main, source) { delivered.add(it) }.also { poll ->
            poll.start({ it.onTokenReceived("fixture") }, { saved++ }, server, "fixture",
                { selections++; JSONArray(it).optJSONObject(0) }, cooldown)
        }

    @Test fun bothOrdersParseOnceAndRespectPriority() {
        for (spotifyFirst in listOf(false, true)) {
            val poll = start()
            val spotify = calls[calls.size - 2]
            val jellyfin = calls.last()
            assertEquals("/Sessions", jellyfin.request().url.encodedPath)
            val before = delivered.size
            val pairs = listOf(spotify to """{"is_playing":true}""", jellyfin to session)
            val ordered = if (spotifyFirst) pairs else pairs.reversed()
            ordered.first().let { it.first.reply(it.second) }
            assertEquals(before, delivered.size)
            ordered.last().let { it.first.reply(it.second) }
            assertSame(poll, delivered.last())
            assertEquals(before + 1, delivered.size)
            assertEquals(before + 1, selections)
            assertEquals("session", poll.jellyfin.getString("Id"))
            val order = listOf("browser", "jellyfin", "spotify")
            assertEquals("browser", poll.activeSource(order, "spotify", true))
            assertEquals("jellyfin", poll.activeSource(order, "spotify", false))
            assertEquals("spotify", poll.activeSource(order.reversed(), "jellyfin", true))
        }
    }

    @Test fun staleRoundCannotJoinWithNewRepliesOrDeliverAfterStop() {
        val old = start()
        calls.first().reply("""{"is_playing":true}""")
        old.cancel()
        assertTrue(calls[1].isCanceled())
        val current = start()
        calls[1].reply(session)
        calls[2].reply("""{"is_playing":false}""")
        assertTrue(delivered.isEmpty())
        calls[3].reply("[]")
        assertEquals(listOf(current), delivered)
        assertEquals("jellyfin", current.activeSource(listOf("spotify","jellyfin"), "jellyfin", false))
    }

    @Test fun queuedMainDeliveryAndDelayedAuthAreCancelled() {
        val queue = mutableListOf<Runnable>()
        val poll = PlaybackPoll(http, Executor { queue.add(it) }, "auto") { delivered.add(it) }
        poll.start({ it.onTokenReceived("fixture") }, { saved++ }, "https://example.invalid", "fixture",
            { JSONArray(it).optJSONObject(0) }, cooldown)
        calls.single().reply(session)
        poll.cancel()
        queue.forEach { it.run() }
        assertEquals(0, saved)
        assertEquals(1, calls.size)
        assertTrue(delivered.isEmpty())
    }

    @Test fun incompleteAndMalformedResponsesStillFinishOnce() {
        start()
        calls.first().reply("{bad")
        calls.last().callback.onFailure(calls.last(), IOException("fixture"))
        assertNull(delivered.single().spotify)
        assertEquals("fixture", delivered.single().jellyfinError)
        start("jellyfin", server = "")
        assertEquals(-1, delivered.last().jellyfinStatus)
        start("spotify")
        calls.last().reply("", 204)
        assertEquals(204, delivered.last().spotifyStatus)
        assertEquals(3, delivered.size)
        assertEquals(3, calls.size)
    }

    @Test fun backoffSuppressesOnlySpotify() {
        start("spotify")
        calls.single().reply("", 429, "16")
        assertEquals(429, delivered.single().spotifyStatus)
        assertEquals(16_000L, cooldown.remaining())
        now = 1000
        start()
        assertEquals(2, calls.size)
        assertEquals("/Sessions", calls.last().request().url.encodedPath)
        now = 20_000
        calls.last().reply(session)
        assertEquals(0L, cooldown.remaining())
        assertEquals(429, delivered.last().spotifyStatus)
        assertEquals("jellyfin", delivered.last().activeSource(listOf("spotify","jellyfin"), "spotify", false))
        for (header in listOf(null, "-1", "0", "bad", "9223372036854775807")) {
            assertEquals(60_000L, PlaybackPoll.retryDelay(header, 60_000L))
            assertEquals(5000L, PlaybackPoll.retryDelay(header, 5000L))
        }
    }

    @Test fun realRateLimitSurvivesCancelledJoin() {
        val poll = start()
        calls.first().reply("", 429, "24")
        assertTrue(delivered.isEmpty())
        poll.cancel()
        now = 4000
        start("spotify")
        assertEquals(20_000L, cooldown.remaining())
        assertEquals(429, delivered.single().spotifyStatus)
        assertEquals(2, calls.size)
    }
}
