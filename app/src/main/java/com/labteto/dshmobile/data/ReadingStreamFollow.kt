package com.labteto.dshmobile.data

import com.labteto.dshmobile.core.wire.dto.SessionReadFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonElement

/**
 * Follow one generation of the Host reading stream.
 *
 * A complete frame sequence is a clean host end, not a carrier failure: the reading projection
 * is disconnected until a fresh baseline arrives and the stream is reopened on the same connection.
 * A thrown failure ends this coroutine; the connection loop owns reconnection and a new generation.
 * The closed-loop reopen mirrors the desktop reading stream's clean-end recovery.
 */
internal suspend fun followReadingStream(
    open: () -> Flow<JsonElement>,
    decode: (JsonElement) -> SessionReadFrame?,
    isCurrent: () -> Boolean,
    onFrame: (SessionReadFrame) -> Unit,
    onEnded: (Throwable?) -> Unit,
    retryDelayMillis: Long = 1_000L,
) {
    while (true) {
        if (!isCurrent()) return
        val failure = try {
            open().collect { item -> decode(item)?.let(onFrame) }
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            failure
        }
        if (!isCurrent()) return
        onEnded(failure)
        if (failure != null) return
        delay(retryDelayMillis)
    }
}
