@file:OptIn(kotlinx.serialization.InternalSerializationApi::class)

package com.labteto.dshmobile.core.wire.dto

import com.labteto.dshmobile.core.wire.decodeFromJsonElement
import com.labteto.dshmobile.core.wire.encodeToJsonElement
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.buildSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Host reading state for one Session (`packages/client/ui-session-status/src/types.ts`).
 *
 * Turn numbers survive log-format migrations. History recorded before the Host service started
 * reads as read: only a turn that ends while the service runs raises a reminder.
 */
@Serializable
data class SessionReadState(
    @SerialName("sessionId") val sessionId: String,
    /** Latest turn that ended while this Host served the Session; 0 when none did. */
    @SerialName("completedTurn") val completedTurn: Int = 0,
    /** Whether [completedTurn] ended with an execution error; older history reads as success. */
    @SerialName("failed") val failed: Boolean = false,
    @SerialName("readTurn") val readTurn: Int = 0,
    @SerialName("manualUnread") val manualUnread: Boolean = false,
)

/**
 * Explicit marks replace the manual reminder; automatic acknowledgements only advance the read
 * position.
 */
@Serializable
@JsonClassDiscriminator("type")
sealed class SessionReadAction {
    @Serializable
    @SerialName("unread")
    class Unread : SessionReadAction()

    @Serializable
    @SerialName("read")
    data class Read(@SerialName("throughTurn") val throughTurn: Int) : SessionReadAction()

    @Serializable
    @SerialName("acknowledge")
    data class Acknowledge(@SerialName("throughTurn") val throughTurn: Int) : SessionReadAction()
}

/**
 * One frame of the `sessionStatus/follow` mux stream.
 *
 * Every connection generation opens with a complete [Baseline]; later frames replace one
 * whole record. A reconnect opens with a new baseline that replaces the whole projection.
 */
@Serializable(with = SessionReadFrameSerializer::class)
sealed class SessionReadFrame {
    @Serializable
    data class Baseline(
        @SerialName("type") val type: String = "baseline",
        @SerialName("items") val items: List<SessionReadState> = emptyList(),
    ) : SessionReadFrame()

    @Serializable
    data class Changed(
        @SerialName("type") val type: String = "changed",
        @SerialName("state") val state: SessionReadState,
    ) : SessionReadFrame()

    /** A frame of an unknown `type`, preserved verbatim. */
    data class Unknown(
        val type: String,
        val raw: JsonElement,
    ) : SessionReadFrame()
}

/** Custom `type`-dispatching serializer for [SessionReadFrame]. */
object SessionReadFrameSerializer : KSerializer<SessionReadFrame> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("SessionReadFrame") {
        element("type", buildSerialDescriptor("kotlin.String", PrimitiveKind.STRING))
    }

    override fun serialize(encoder: Encoder, value: SessionReadFrame) {
        val json: JsonElement = when (value) {
            is SessionReadFrame.Baseline ->
                encodeToJsonElement(SessionReadFrame.Baseline.serializer(), value)
            is SessionReadFrame.Changed ->
                encodeToJsonElement(SessionReadFrame.Changed.serializer(), value)
            is SessionReadFrame.Unknown -> value.raw
        }
        (encoder as JsonEncoder).encodeJsonElement(json)
    }

    override fun deserialize(decoder: Decoder): SessionReadFrame {
        val json = (decoder as JsonDecoder).decodeJsonElement().jsonObject
        return when (val type = json["type"]?.jsonPrimitive?.contentOrNull ?: "") {
            "baseline" -> decodeFromJsonElement(SessionReadFrame.Baseline.serializer(), json)
            "changed" -> decodeFromJsonElement(SessionReadFrame.Changed.serializer(), json)
            else -> SessionReadFrame.Unknown(type, json)
        }
    }
}
