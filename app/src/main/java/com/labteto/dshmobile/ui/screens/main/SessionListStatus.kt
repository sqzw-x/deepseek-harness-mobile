package com.labteto.dshmobile.ui.screens.main

import com.labteto.dshmobile.data.SessionRow

/**
 * The one status mark a session row shows. The precedence mirrors the desktop session status table:
 * a pending interaction is the most important fact, live work outranks unread completions, and
 * an idle session carries the neutral dot. A parent is never running by inheritance; running
 * subagents are their own state and only raise [Subagents]. Archived rows hide unread and idle
 * marks but keep live work visible.
 */
internal enum class SessionStatusMark { NeedsYou, Running, Subagents, UnreadDone, UnreadFailed, Idle }

internal fun sessionStatusMark(session: SessionRow, showUnread: Boolean = true): SessionStatusMark = when {
    session.pendingInteraction != null -> SessionStatusMark.NeedsYou
    session.running -> SessionStatusMark.Running
    session.runningSubagentCount > 0 -> SessionStatusMark.Subagents
    showUnread && session.completionUnread && session.completionFailed -> SessionStatusMark.UnreadFailed
    showUnread && session.completionUnread -> SessionStatusMark.UnreadDone
    else -> SessionStatusMark.Idle
}

/** The mark a row actually draws: an archived row leaves its leading cell empty when unread or idle. */
internal fun sessionStatusMarkShown(session: SessionRow, showUnread: Boolean = true): SessionStatusMark? {
    val mark = sessionStatusMark(session, showUnread)
    return if (!showUnread && mark == SessionStatusMark.Idle) null else mark
}

/** The sessions the drawer may show as its top-level rows. Subagents are nested under a parent. */
internal fun topLevelSessions(sessions: List<SessionRow>, nestedIds: Set<String>): List<SessionRow> =
    sessions.filterNot { it.sessionId in nestedIds }

/**
 * What the quick filter chips count: every top-level session once, whether its own turn runs or
 * only a direct subagent does. A subagent is not a top-level session and must not inflate any count.
 */
internal data class SessionFilterCounts(val all: Int, val running: Int, val needsYou: Int)

internal fun sessionFilterCounts(sessions: List<SessionRow>, nestedIds: Set<String>): SessionFilterCounts {
    val roots = topLevelSessions(sessions, nestedIds)
    return SessionFilterCounts(
        all = roots.size,
        running = roots.count { it.running || it.runningSubagentCount > 0 },
        needsYou = roots.count { it.pendingInteraction != null },
    )
}

/** The Running filter follows the primary live mark: own turn or running direct subagents. */
internal fun sessionIsRunning(session: SessionRow): Boolean = session.running || session.runningSubagentCount > 0
