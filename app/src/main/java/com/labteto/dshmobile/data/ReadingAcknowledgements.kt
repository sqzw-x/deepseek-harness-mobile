package com.labteto.dshmobile.data

import com.labteto.dshmobile.core.session.SessionEventEnvelope
import com.labteto.dshmobile.core.wire.dto.SessionReadState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Derived Session status shared by the store and its pure tests (`ui-session-status` desktop
 * semantics): own running is tracked separately from reading records, and a parent never reads as
 * running just because a child is.
 */
internal fun completionUnreadOf(record: SessionReadState?, viewing: Boolean = false): Boolean =
    record != null && (record.manualUnread || (!viewing && record.completedTurn > record.readTurn))

internal fun completionFailedOf(record: SessionReadState?, viewing: Boolean = false): Boolean =
    completionUnreadOf(record, viewing) && record?.failed == true

/**
 * Number of running direct subagent children per parent Session.
 *
 * The desktop reads this from the parent's `subagentCatalog`; mobile keeps the children as rows
 * carrying `parentSessionId` and `origin == subagent`, so the same fact is a direct-child count.
 * Only the child's own running state counts, and only direct children are counted.
 */
internal fun runningSubagentCounts(sessions: Map<String, SessionRow>): Map<String, Int> {
    val counts = HashMap<String, Int>()
    for (row in sessions.values) {
        if (!row.running || row.origin != SUBAGENT_ORIGIN) continue
        val parent = row.parentSessionId ?: continue
        counts[parent] = (counts[parent] ?: 0) + 1
    }
    return counts
}

/**
 * Whether the loaded Session body reaches [completedTurn].
 *
 * Mirrors the desktop acknowledgement check: a `turn/end` at or after the completed turn, or a
 * later `turn/start`, proves the view holds content through that completion. Turn 0 needs no body.
 */
internal fun eventsReachCompletedTurn(events: List<SessionEventEnvelope>, completedTurn: Int): Boolean {
    if (completedTurn <= 0) return true
    return events.any { envelope ->
        val turn = ((envelope.data as? JsonObject)?.get("turn") as? JsonPrimitive)?.intOrNull ?: return@any false
        when (envelope.type) {
            "turn/end" -> turn >= completedTurn
            "turn/start" -> turn > completedTurn
            else -> false
        }
    }
}

/** One Host-confirmed reading action the main view should send. */
internal data class ReadingAckDecision(
    val sessionId: String,
    val throughTurn: Int,
    /** True for `read`, which clears the manual reminder of a Session the main view switched to. */
    val clearManualUnread: Boolean,
)

/**
 * Pure decision state for visible main-view acknowledgements.
 *
 * A selection change, including the first selection after attach, enters the Session the next
 * acknowledgement may clear manual unread for. A replaced binding for the same Session is not an
 * entry, and foreground transitions only reset retry state. Host reading records stay the source
 * of truth: the caller sends [ReadingAckDecision] and waits for the changed stream frame.
 */
internal class ReadingAcknowledgementGate {
    private var started = false
    private var selected: String? = null
    private var foreground = false
    private var bindingEpoch = 0L
    private var entered: String? = null
    private var attemptedTurn: Int? = null

    fun evaluate(
        selection: String?,
        foreground: Boolean,
        bindingEpoch: Long,
        readingReady: Boolean,
        recordOf: (String?) -> SessionReadState?,
        bodyLoaded: (Int) -> Boolean,
    ): ReadingAckDecision? {
        if (!started) {
            started = true
            selected = selection
            this.foreground = foreground
            this.bindingEpoch = bindingEpoch
            entered = selection
            attemptedTurn = null
        } else {
            if (selection != selected) {
                selected = selection
                entered = selection
                attemptedTurn = null
            }
            if (foreground != this.foreground) {
                this.foreground = foreground
                attemptedTurn = null
            }
            if (bindingEpoch != this.bindingEpoch) {
                this.bindingEpoch = bindingEpoch
                attemptedTurn = null
            }
        }
        // A ready baseline settles the entry: the manual reminder is gone or the Session has none.
        if (readingReady) {
            val entry = entered
            if (entry != null && recordOf(entry)?.manualUnread != true) entered = null
        }
        if (!foreground || !readingReady || selection == null) return null
        val record = recordOf(selection) ?: return null
        if (record.sessionId != selection) return null
        val clearing = entered == selection
        // A natural acknowledgement only advances an unread completion; an entry clears manual unread.
        if (!clearing && record.completedTurn <= record.readTurn) return null
        // One attempt per completed turn until the view re-enters or focus/binding changes.
        if (attemptedTurn == record.completedTurn) return null
        // The loaded body, even when it is empty for turn 0, gates the attempt; a snapshot is content.
        if (!bodyLoaded(record.completedTurn)) return null
        attemptedTurn = record.completedTurn
        entered = null
        return ReadingAckDecision(selection, record.completedTurn, clearing)
    }
}
