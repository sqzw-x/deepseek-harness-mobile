package com.labteto.dshmobile.core.wire.dto

import com.labteto.dshmobile.core.wire.DshApiClient
import com.labteto.dshmobile.core.wire.RpcHttpResponse
import com.labteto.dshmobile.core.wire.RpcTransport
import com.labteto.dshmobile.core.wire.WireJson
import com.labteto.dshmobile.core.wire.encodeToJsonElement
import kotlinx.io.Source
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The 0.4.0 reading-record wire: baseline/changed frames, action shapes and mark argument names. */
class SessionStatusDtosTest {
    private class Transport : RpcTransport {
        override suspend fun post(path: String, body: String): RpcHttpResponse = error("unused")
        override suspend fun <T> download(path: String, consume: (String?, String?, Source) -> T): T = error("unused")
        override suspend fun upload(path: String, contentType: String, contentLength: Long, body: Source, onProgress: ((Long) -> Unit)?): RpcHttpResponse = error("unused")
    }

    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun `reading baseline and changed frames decode`() {
        val baseline = WireJson.decodeFromJsonElement(
            SessionReadFrameSerializer,
            obj("""{"type":"baseline","items":[{"sessionId":"s","completedTurn":2,"failed":true,"readTurn":1,"manualUnread":false}]}"""),
        ) as SessionReadFrame.Baseline
        val state = baseline.items.single()
        assertEquals("s", state.sessionId)
        assertEquals(2, state.completedTurn)
        assertTrue(state.failed)
        assertEquals(1, state.readTurn)
        assertFalse(state.manualUnread)

        val changed = WireJson.decodeFromJsonElement(
            SessionReadFrameSerializer,
            obj("""{"type":"changed","state":{"sessionId":"s","completedTurn":3,"failed":false,"readTurn":2,"manualUnread":true}}"""),
        ) as SessionReadFrame.Changed
        assertEquals("s", changed.state.sessionId)
        assertEquals(3, changed.state.completedTurn)
        assertTrue(changed.state.manualUnread)

        val unknown = WireJson.decodeFromJsonElement(
            SessionReadFrameSerializer,
            obj("""{"type":"later","extra":1}"""),
        ) as SessionReadFrame.Unknown
        assertEquals("later", unknown.type)
    }

    @Test fun `reading actions use their wire type and turn field`() {
        val unread = encodeToJsonElement(SessionReadAction.serializer(), SessionReadAction.Unread()).jsonObject
        assertEquals(setOf("type"), unread.keys)
        assertEquals("unread", unread["type"]?.jsonPrimitive?.content)
        assertFalse("throughTurn" in unread)

        val read = encodeToJsonElement(SessionReadAction.serializer(), SessionReadAction.Read(throughTurn = 3)).jsonObject
        assertEquals("read", read["type"]?.jsonPrimitive?.content)
        assertEquals(3, read["throughTurn"]?.jsonPrimitive?.content?.toInt())

        val acknowledge = encodeToJsonElement(
            SessionReadAction.serializer(),
            SessionReadAction.Acknowledge(throughTurn = 2),
        ).jsonObject
        assertEquals("acknowledge", acknowledge["type"]?.jsonPrimitive?.content)
        assertEquals(2, acknowledge["throughTurn"]?.jsonPrimitive?.content?.toInt())
    }

    @Test fun `mark arguments use the sessionId and action names`() {
        val api = DshApiClient(Transport())
        val args = api.sessionStatusMarkArgs("s", SessionReadAction.Acknowledge(throughTurn = 4))
        assertEquals(setOf("sessionId", "action"), args.keys)
        assertEquals("s", args["sessionId"]?.jsonPrimitive?.content)
        val action = args["action"]!!.jsonObject
        assertEquals("acknowledge", action["type"]?.jsonPrimitive?.content)
        assertEquals(4, action["throughTurn"]?.jsonPrimitive?.content?.toInt())
    }
}
