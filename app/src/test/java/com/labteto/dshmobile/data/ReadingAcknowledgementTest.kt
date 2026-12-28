package com.labteto.dshmobile.data

import com.labteto.dshmobile.core.wire.dto.SessionReadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingAcknowledgementTest {

    private fun record(
        sessionId: String = "s",
        completedTurn: Int = 1,
        readTurn: Int = 0,
        manualUnread: Boolean = false,
        failed: Boolean = false,
    ) = SessionReadState(
        sessionId = sessionId,
        completedTurn = completedTurn,
        failed = failed,
        readTurn = readTurn,
        manualUnread = manualUnread,
    )

    private fun gateDecision(
        gate: ReadingAcknowledgementGate,
        record: SessionReadState?,
        selection: String? = "s",
        foreground: Boolean = true,
        ready: Boolean = true,
        bindingEpoch: Long = 0L,
        body: Boolean = true,
    ) = gate.evaluate(
        selection = selection,
        foreground = foreground,
        bindingEpoch = bindingEpoch,
        readingReady = ready,
        recordOf = { id -> record?.takeIf { it.sessionId == id } },
        bodyLoaded = { body },
    )

    @Test fun `waits for foreground, reading baseline and body before acknowledging`() {
        val gate = ReadingAcknowledgementGate()
        assertNull(gateDecision(gate, record(), foreground = false))
        assertNull(gateDecision(gate, null))
        val hiddenBody = gateDecision(gate, record(completedTurn = 2, readTurn = 1), body = false)
        assertNull(hiddenBody)
        val decision = gateDecision(gate, record(completedTurn = 2, readTurn = 1))
        assertEquals(ReadingAckDecision("s", throughTurn = 2, clearManualUnread = false), decision)
    }

    @Test fun `a natural acknowledgement does not retry the same turn`() {
        val gate = ReadingAcknowledgementGate()
        val first = gateDecision(gate, record(completedTurn = 2, readTurn = 1))
        assertTrue(first != null)
        assertNull(gateDecision(gate, record(completedTurn = 2, readTurn = 1)))
        val next = gateDecision(gate, record(completedTurn = 3, readTurn = 1))
        assertEquals(3, next?.throughTurn)
    }

    @Test fun `an entered Session clears manual unread with read even before any completion`() {
        val gate = ReadingAcknowledgementGate()
        assertNull(gateDecision(gate, record(completedTurn = 0, readTurn = 0, manualUnread = true), ready = false))
        val decision = gateDecision(gate, record(completedTurn = 0, readTurn = 0, manualUnread = true))
        assertEquals(ReadingAckDecision("s", throughTurn = 0, clearManualUnread = true), decision)
    }

    @Test fun `an unready baseline keeps the entry until the manual mark is readable`() {
        val gate = ReadingAcknowledgementGate()
        val marked = record(manualUnread = true, readTurn = 1, completedTurn = 1)
        assertNull(gateDecision(gate, marked, ready = false))
        val decision = gateDecision(gate, marked)
        assertEquals(ReadingAckDecision("s", throughTurn = 1, clearManualUnread = true), decision)
    }

    @Test fun `later activity in the open Session preserves manual unread`() {
        val gate = ReadingAcknowledgementGate()
        assertEquals(false, gateDecision(gate, record(completedTurn = 1, readTurn = 0))?.clearManualUnread)
        val marked = record(completedTurn = 1, readTurn = 1, manualUnread = true)
        assertNull(gateDecision(gate, marked))
        assertNull(gateDecision(gate, marked, foreground = false))
        assertNull(gateDecision(gate, marked))
    }

    @Test fun `leaving and re-entering clears manual unread, and only a switch counts`() {
        val gate = ReadingAcknowledgementGate()
        assertEquals(false, gateDecision(gate, record(completedTurn = 1, readTurn = 0))?.clearManualUnread)
        val marked = record(completedTurn = 1, readTurn = 1, manualUnread = true)
        assertNull(gateDecision(gate, marked, bindingEpoch = 1))
        assertNull(gateDecision(gate, marked, selection = "other", body = false))
        val reentered = gateDecision(gate, marked)
        assertEquals(ReadingAckDecision("s", throughTurn = 1, clearManualUnread = true), reentered)
    }

    @Test fun `a failed acknowledgement retries after foreground returns, not in a loop`() {
        val gate = ReadingAcknowledgementGate()
        val record = record(completedTurn = 2, readTurn = 1)
        assertTrue(gateDecision(gate, record) != null)
        assertNull(gateDecision(gate, record))
        assertNull(gateDecision(gate, record, foreground = false))
        val retried = gateDecision(gate, record)
        assertEquals(2, retried?.throughTurn)
    }

    @Test fun `another client clearing manual unread drops the entry`() {
        val gate = ReadingAcknowledgementGate()
        assertNull(gateDecision(gate, null, ready = false))
        assertNull(gateDecision(gate, record(completedTurn = 1, readTurn = 1, manualUnread = true), body = false))
        assertNull(gateDecision(gate, record(completedTurn = 1, readTurn = 1, manualUnread = false)))
        val decision = gateDecision(gate, record(completedTurn = 1, readTurn = 0, manualUnread = true))
        assertEquals(ReadingAckDecision("s", throughTurn = 1, clearManualUnread = false), decision)
    }

    @Test fun `manual unread at a read completion needs no action without a new entry`() {
        val gate = ReadingAcknowledgementGate()
        assertNull(gateDecision(gate, record(completedTurn = 1, readTurn = 1, manualUnread = false)))
        assertNull(gateDecision(gate, record(completedTurn = 1, readTurn = 1, manualUnread = true)))
    }
}
