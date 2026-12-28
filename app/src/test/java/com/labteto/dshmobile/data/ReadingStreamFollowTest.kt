package com.labteto.dshmobile.data

import com.labteto.dshmobile.core.wire.decodeFromJsonElement
import com.labteto.dshmobile.core.wire.WireJson
import com.labteto.dshmobile.core.wire.dto.SessionReadFrame
import com.labteto.dshmobile.core.wire.dto.SessionReadFrameSerializer
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ReadingStreamFollowTest {
    private fun baseline(turn: Int): JsonElement = WireJson.parseToJsonElement(
        """{"type":"baseline","items":[{"sessionId":"s","completedTurn":$turn,"readTurn":0,"manualUnread":false}]}"""
    )

    private fun decode(item: JsonElement): SessionReadFrame? =
        runCatching { decodeFromJsonElement(SessionReadFrameSerializer, item) }.getOrNull()

    @Test fun `clean host end disconnects and reopens for a fresh baseline`() = runTest {
        var opens = 0
        val ended = mutableListOf<Throwable?>()
        val frames = mutableListOf<SessionReadFrame>()
        backgroundScope.launch {
            followReadingStream(
                open = {
                    opens += 1
                    if (opens == 1) flowOf(baseline(1)) else flow {
                        emit(baseline(2))
                        awaitCancellation()
                    }
                },
                decode = ::decode,
                isCurrent = { true },
                onFrame = { frames += it },
                onEnded = { ended += it },
                retryDelayMillis = 1_000L,
            )
        }
        runCurrent()
        assertEquals(1, opens)
        assertEquals(1, ended.size)
        assertNull(ended.single())
        assertEquals(1, frames.size)

        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(2, opens)
        assertEquals(1, ended.size)
        assertEquals(2, (frames.last() as SessionReadFrame.Baseline).items.single().completedTurn)
    }

    @Test fun `terminal failure waits for a new generation instead of retrying in place`() = runTest {
        var opens = 0
        val failure = IllegalStateException("socket")
        val ended = mutableListOf<Throwable?>()
        backgroundScope.launch {
            followReadingStream(
                open = {
                    opens += 1
                    flow<JsonElement> { throw failure }
                },
                decode = ::decode,
                isCurrent = { true },
                onFrame = {},
                onEnded = { ended += it },
                retryDelayMillis = 1_000L,
            )
        }
        runCurrent()
        assertEquals(1, opens)
        assertEquals(listOf(failure), ended)
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(1, opens)
    }

    @Test fun `a superseded generation neither reports an end nor reopens`() = runTest {
        var current = true
        var opens = 0
        val ended = mutableListOf<Throwable?>()
        backgroundScope.launch {
            followReadingStream(
                open = {
                    opens += 1
                    flowOf(baseline(1))
                },
                decode = ::decode,
                isCurrent = { current },
                onFrame = { current = false },
                onEnded = { ended += it },
                retryDelayMillis = 1_000L,
            )
        }
        runCurrent()
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(1, opens)
        assertEquals(emptyList<Throwable?>(), ended)
    }
}
