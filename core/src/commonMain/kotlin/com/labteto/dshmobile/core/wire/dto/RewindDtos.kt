package com.labteto.dshmobile.core.wire.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * The `dsh-rewind-plugin` HTTP contract, from the plugin's own `lib/index.js`.
 *
 * From release 0.28 the plugin registers host routes rather than a host command, so none of this
 * travels in an RPC envelope: every answer is bare JSON, `{ok: true, value}` or
 * `{ok: false, error: {code, message}}`, and the plugin versions the payload itself through
 * `health.contract` rather than the harness protocol. The resource names are testable, and the
 * picker owns its own guard ([RewindPreview.headSeq]) against a conversation moving underneath it.
 */

/** One message the picker offers, from `POST /api/dsh-rewind/candidates`. */
@Serializable
data class RewindCandidate(
    @SerialName("seq") val seq: Long,
    /** Milliseconds since the epoch; the sheet shows it as the row's badge. */
    @SerialName("time") val time: Long = 0L,
    /** The message's text, already cut down for a row. */
    @SerialName("preview") val preview: String = "",
)

@Serializable
data class RewindCandidates(
    @SerialName("candidates") val candidates: List<RewindCandidate> = emptyList(),
)

/** What a commit puts back in the composer: the message itself, and its attachments. */
@Serializable
data class RewindWithdraw(
    @SerialName("text") val text: String = "",
    @SerialName("attachments") val attachments: List<JsonElement> = emptyList(),
)

/** One workspace file the file half of a rewind would touch. */
@Serializable
data class RewindFileChange(
    @SerialName("path") val path: String,
    /** `restore` writes checkpointed content back; `delete` removes a file added since. */
    @SerialName("action") val action: String,
)

/** A file the restore leaves alone, with the plugin's reason. */
@Serializable
data class RewindFileSkip(
    @SerialName("path") val path: String,
    @SerialName("reason") val reason: String = "",
)

/**
 * The file half's plan. `available: false` still allows the conversation alone to be rewound;
 * [reason] then says why the files are out of reach (`no-checkpoint`, `checkpointing-disabled`,
 * `store-unsupported`).
 */
@Serializable
data class RewindFilePlan(
    @SerialName("available") val available: Boolean = false,
    @SerialName("reason") val reason: String? = null,
    @SerialName("changes") val changes: List<RewindFileChange> = emptyList(),
    @SerialName("skipped") val skipped: List<RewindFileSkip> = emptyList(),
)

/** `POST /api/dsh-rewind/v1/preview`: what a commit would do, and the head it was computed on. */
@Serializable
data class RewindPreview(
    /** Echoed back to `commit`: a head that moved since is refused, not applied blind. */
    @SerialName("headSeq") val headSeq: Long = 0L,
    @SerialName("withdraw") val withdraw: RewindWithdraw? = null,
    @SerialName("files") val files: RewindFilePlan? = null,
)

/** The conversation half's result: every message after the target is gone. */
@Serializable
data class RewindConversationResult(
    @SerialName("rewound") val rewound: Boolean = false,
)

/** A file the restore failed on, with the failure's own message. */
@Serializable
data class RewindFileFailure(
    @SerialName("path") val path: String,
    @SerialName("message") val message: String = "",
)

/** [applied] `false` carries [reason]; the conversation half may still have been rewound. */
@Serializable
data class RewindFilesResult(
    @SerialName("applied") val applied: Boolean = false,
    @SerialName("reason") val reason: String? = null,
    @SerialName("restored") val restored: List<String> = emptyList(),
    @SerialName("deleted") val deleted: List<String> = emptyList(),
    @SerialName("skipped") val skipped: List<RewindFileSkip> = emptyList(),
    @SerialName("failed") val failed: List<RewindFileFailure> = emptyList(),
)

/** `POST /api/dsh-rewind/v1/commit`. */
@Serializable
data class RewindCommit(
    @SerialName("conversation") val conversation: RewindConversationResult? = null,
    @SerialName("files") val files: RewindFilesResult? = null,
)

/** The `mode` field of a commit. */
object RewindModes {
    /** Withdraw the messages after the target; touch no file. */
    const val CONVERSATION = "conversation"

    /** Withdraw them and apply the checkpointed files. */
    const val BOTH = "both"
}
