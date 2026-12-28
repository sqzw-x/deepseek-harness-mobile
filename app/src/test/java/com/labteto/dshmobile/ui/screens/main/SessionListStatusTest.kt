package com.labteto.dshmobile.ui.screens.main

import com.labteto.dshmobile.data.SessionRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionListStatusTest {
    private fun row(
        id: String,
        running: Boolean = false,
        subagents: Int = 0,
        unread: Boolean = false,
        failed: Boolean = false,
        pending: String? = null,
        origin: String? = null,
        parent: String? = null,
    ) = SessionRow(
        sessionId = id,
        title = id,
        running = running,
        blank = false,
        parentSessionId = parent,
        origin = origin,
        cwd = "/work",
        agentPreset = null,
        updatedAt = 1L,
        pendingInteraction = pending,
        runningSubagentCount = subagents,
        completionUnread = unread,
        completionFailed = failed,
    )

    @Test fun `the status mark follows desktop precedence`() {
        assertEquals(SessionStatusMark.NeedsYou, sessionStatusMark(row("a", running = true, subagents = 1, unread = true, pending = "approval")))
        assertEquals(SessionStatusMark.Running, sessionStatusMark(row("a", running = true, subagents = 1, unread = true)))
        assertEquals(SessionStatusMark.Subagents, sessionStatusMark(row("a", subagents = 1, unread = true)))
        assertEquals(SessionStatusMark.UnreadDone, sessionStatusMark(row("a", unread = true)))
        assertEquals(SessionStatusMark.UnreadFailed, sessionStatusMark(row("a", unread = true, failed = true)))
        assertEquals(SessionStatusMark.Idle, sessionStatusMark(row("a")))
    }

    @Test fun `archived rows suppress unread and idle marks but keep live work`() {
        assertNull(sessionStatusMarkShown(row("a", unread = true), showUnread = false))
        assertNull(sessionStatusMarkShown(row("a"), showUnread = false))
        assertEquals(SessionStatusMark.Running, sessionStatusMarkShown(row("a", running = true, unread = true), showUnread = false))
        assertEquals(SessionStatusMark.Subagents, sessionStatusMarkShown(row("a", subagents = 1), showUnread = false))
        assertEquals(SessionStatusMark.NeedsYou, sessionStatusMarkShown(row("a", unread = true, pending = "question"), showUnread = false))
    }

    @Test fun `filter counts include only top-level sessions`() {
        val sessions = listOf(
            row("parent", subagents = 1),
            row("child", running = true, origin = "subagent", parent = "parent"),
            row("other", pending = "approval"),
            row("grandchild", unread = true, origin = "subagent", parent = "child"),
        )
        val counts = sessionFilterCounts(sessions, setOf("child", "grandchild"))
        assertEquals(2, counts.all)
        assertEquals(1, counts.running)
        assertEquals(1, counts.needsYou)
        assertEquals(listOf("parent", "other"), topLevelSessions(sessions, setOf("child", "grandchild")).map { it.sessionId })
        assertTrue(sessionIsRunning(sessions[0]))
        assertFalse(sessionIsRunning(sessions[3]))
    }
}
