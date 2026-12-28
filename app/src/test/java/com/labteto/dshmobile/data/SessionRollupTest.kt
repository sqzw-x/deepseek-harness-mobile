package com.labteto.dshmobile.data

import com.labteto.dshmobile.core.wire.dto.SessionReadState
import com.labteto.dshmobile.core.session.SessionEventEnvelope
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Desktop 0.4.0 status semantics: a Session's own running state never rolls up from descendants;
 * running subagents are counted separately for their direct parent, and completion flags derive
 * only from the latest Host reading record.
 */
class SessionRollupTest {

    private fun row(
        id: String,
        parent: String? = null,
        running: Boolean = false,
        origin: String? = null,
    ) = SessionRow(id, id, running, false, parent, origin, null, null, 0L, null)

    private fun counts(vararg rows: SessionRow) = runningSubagentCounts(rows.associateBy { it.sessionId })

    @Test fun `a running subagent counts for its parent without making the parent running`() {
        val parent = row("p")
        val child = row("c", parent = "p", running = true, origin = SUBAGENT_ORIGIN)
        val result = runningSubagentCounts(mapOf(parent.sessionId to parent, child.sessionId to child))
        assertEquals(1, result["p"])
        assertFalse(parent.running)
        assertTrue(child.running)
    }

    @Test fun `only direct subagent children of a running parent row count`() {
        val rows = arrayOf(
            row("root"),
            row("child", parent = "root", origin = SUBAGENT_ORIGIN),
            row("leaf", parent = "child", running = true, origin = SUBAGENT_ORIGIN),
            row("fork", parent = "root", running = true),
            row("sibling", parent = "root", running = true, origin = "subagent"),
        )
        val result = counts(*rows)
        assertEquals(1, result["child"])
        assertEquals(1, result["root"])
        assertNull(result["sibling"])
    }

    @Test fun `several running children accumulate`() {
        val rows = arrayOf(
            row("p"),
            row("a", parent = "p", running = true, origin = SUBAGENT_ORIGIN),
            row("b", parent = "p", running = true, origin = SUBAGENT_ORIGIN),
            row("idle", parent = "p", origin = SUBAGENT_ORIGIN),
        )
        assertEquals(2, counts(*rows)["p"])
    }

    @Test fun `an idle tree counts nothing`() {
        assertTrue(counts(row("a"), row("b", parent = "a", origin = SUBAGENT_ORIGIN)).isEmpty())
    }

    @Test fun `completion unread is a manual mark or a completion beyond the read turn`() {
        val read = SessionReadState("s", completedTurn = 2, failed = false, readTurn = 2, manualUnread = false)
        assertFalse(completionUnreadOf(read))
        assertTrue(completionUnreadOf(read.copy(manualUnread = true)))
        assertTrue(completionUnreadOf(read.copy(readTurn = 1)))
        assertFalse(completionUnreadOf(null))
        assertFalse(completionFailedOf(read.copy(failed = true)))
        assertTrue(completionFailedOf(read.copy(readTurn = 1, failed = true)))
        assertFalse(completionFailedOf(read.copy(readTurn = 1, failed = false)))
    }

    @Test fun `the viewed open Session hides only the natural unread completion`() {
        val natural = SessionReadState("s", completedTurn = 2, failed = true, readTurn = 1)
        assertFalse(completionUnreadOf(natural, viewing = true))
        assertFalse(completionFailedOf(natural, viewing = true))
        assertTrue(completionUnreadOf(natural, viewing = false))
        assertTrue(completionFailedOf(natural, viewing = false))
        val manual = natural.copy(readTurn = 2, manualUnread = true)
        assertTrue(completionUnreadOf(manual, viewing = true))
        assertTrue(completionFailedOf(manual, viewing = true))
    }

    @Test fun `loaded body reaches the completed turn only through its turn boundary`() {
        fun event(type: String, turn: Int) = SessionEventEnvelope(type, 1L, 0L, JsonObject(mapOf("turn" to JsonPrimitive(turn))))
        val events = listOf(event("turn/start", 2), event("assistant/chunk", 2))
        assertTrue(eventsReachCompletedTurn(events, 0))
        assertFalse(eventsReachCompletedTurn(events, 2))
        assertTrue(eventsReachCompletedTurn(events + event("turn/end", 2), 2))
        assertTrue(eventsReachCompletedTurn(listOf(event("turn/start", 3)), 2))
        assertFalse(eventsReachCompletedTurn(listOf(event("turn/end", 1)), 2))
    }
}
