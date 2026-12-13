package com.labteto.dshmobile.ui.screens.main.commands

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.labteto.dshmobile.R
import com.labteto.dshmobile.core.session.ChatBlock
import com.labteto.dshmobile.core.session.ConversationSnapshot
import com.labteto.dshmobile.core.session.UserMessageNode
import com.labteto.dshmobile.core.wire.RpcError
import com.labteto.dshmobile.core.wire.RpcResult
import com.labteto.dshmobile.core.wire.dto.RewindCandidate
import com.labteto.dshmobile.core.wire.dto.RewindCandidates
import com.labteto.dshmobile.core.wire.dto.RewindCommit
import com.labteto.dshmobile.core.wire.dto.RewindFileChange
import com.labteto.dshmobile.core.wire.dto.RewindFilePlan
import com.labteto.dshmobile.core.wire.dto.RewindPreview
import com.labteto.dshmobile.core.wire.dto.RewindWithdraw
import com.labteto.dshmobile.data.CommandOutcome
import com.labteto.dshmobile.ui.theme.DshTheme
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * The shared popup-select sheet driving the dsh-rewind port against a scripted plugin: the steps it
 * shows, what each tap asks for, and that a failure is retried in place rather than closing the
 * sheet. The plugin answers HTTP routes now, so the scripted host answers those.
 */
class PopupSelectSheetTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)

    private class ScriptedHost(
        override val conversation: ConversationSnapshot?,
        private val candidates: () -> RpcResult<RewindCandidates>,
        private val preview: () -> RpcResult<RewindPreview>,
        private val commit: () -> RpcResult<RewindCommit>,
    ) : CommandContext {
        val asked = CopyOnWriteArrayList<String>()
        @Volatile var text = ""
        override val draft: String get() = text
        override suspend fun run(line: String): CommandOutcome = error("the picker talks to the plugin's routes")
        override fun setDraft(text: String) { this.text = text }
        override suspend fun rewindCandidates(): RpcResult<RewindCandidates> =
            candidates().also { asked += "candidates" }
        override suspend fun rewindPreview(seq: Long): RpcResult<RewindPreview> =
            preview().also { asked += "preview:$seq" }
        override suspend fun rewindCommit(seq: Long, headSeq: Long, mode: String): RpcResult<RewindCommit> =
            commit().also { asked += "commit:$seq:$mode" }
    }

    private val fullText = "Refactor the parser so it handles nested quotes,\nthen rerun every test in the module."
    private val preview = "Refactor the parser so it handles nested quotes, then rerun every test in the m…"
    private val conversation = ConversationSnapshot(
        sessionId = "s",
        nodes = listOf(UserMessageNode(20, "m20", listOf(ChatBlock("text", fullText)), "user")),
    )

    private fun candidates() = RpcResult.Ok(RewindCandidates(listOf(RewindCandidate(20, 1759900000000, preview))))

    private fun impact() = RpcResult.Ok(
        RewindPreview(
            headSeq = 30,
            withdraw = RewindWithdraw(fullText),
            files = RewindFilePlan(
                available = true,
                changes = listOf(
                    RewindFileChange("src/A.kt", "restore"),
                    RewindFileChange("src/New.kt", "delete"),
                ),
            ),
        ),
    )

    private fun host(
        candidates: () -> RpcResult<RewindCandidates> = ::candidates,
        commit: () -> RpcResult<RewindCommit> = { RpcResult.Ok(RewindCommit()) },
    ) = ScriptedHost(conversation, candidates, ::impact, commit)

    /** Show the sheet the way the chat screen does; the returned probe says whether it closed itself. */
    private fun open(host: ScriptedHost): () -> Boolean {
        var open by mutableStateOf(true)
        compose.setContent {
            DshTheme {
                if (open) PopupSelectSheet("rewind", RewindDecoration.ui as CommandUiSpec.PopupSelect, host) { open = false }
            }
        }
        return { !open }
    }

    private fun waitForText(text: String, substring: Boolean = false) =
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text, substring).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun conversationOnlyRewindRefillsTheWholeMessage() {
        val host = host()
        val closed = open(host)
        waitForText(preview)
        compose.onNodeWithText(preview).performClick()
        waitForText(text(R.string.rewind_mode_both_hint))
        compose.onNodeWithText(text(R.string.rewind_mode_chat)).performClick()
        compose.waitUntil(5_000) { closed() }
        assertEquals(listOf("candidates", "preview:20", "commit:20:conversation"), host.asked.toList())
        assertEquals(fullText, host.text)
    }

    @Test
    fun fileRestoreListsItsImpactAndWaitsForConfirmation() {
        val host = host()
        val closed = open(host)
        waitForText(preview)
        compose.onNodeWithText(preview).performClick()
        waitForText(text(R.string.rewind_mode_both_hint))
        compose.onNodeWithText(text(R.string.rewind_mode_both)).performClick()
        waitForText("src/New.kt", substring = true)
        compose.onNodeWithText("src/A.kt", substring = true).assertIsDisplayed()
        assertEquals("nothing runs before the confirmation", 2, host.asked.size)

        compose.onNodeWithText(text(R.string.common_back)).performClick()
        waitForText(text(R.string.rewind_mode_both))
        compose.onNodeWithText(text(R.string.rewind_mode_both)).performClick()
        waitForText(text(R.string.rewind_confirm))
        compose.onNodeWithText(text(R.string.rewind_confirm)).performClick()
        compose.waitUntil(5_000) { closed() }
        assertEquals(listOf("candidates", "preview:20", "commit:20:both"), host.asked.toList())
    }

    @Test
    fun aFailedCandidateListRetriesInPlace() {
        var calls = 0
        val host = host(candidates = {
            if (calls++ == 0) RpcResult.Err(RpcError("internal", "host busy")) else candidates()
        })
        open(host)
        waitForText("host busy")
        compose.onNodeWithText(text(R.string.common_retry)).performClick()
        waitForText(preview)
        compose.onNodeWithText(preview).assertIsDisplayed()
    }

    @Test
    fun aFailedRewindStaysOpenAndCanBeTappedAgain() {
        var calls = 0
        val host = host(commit = {
            if (calls++ == 0) RpcResult.Err(RpcError("turn-running", "A rewind is already running for this session; please wait."))
            else RpcResult.Ok(RewindCommit())
        })
        val closed = open(host)
        waitForText(preview)
        compose.onNodeWithText(preview).performClick()
        waitForText(text(R.string.rewind_mode_both_hint))
        compose.onNodeWithText(text(R.string.rewind_mode_chat)).performClick()
        waitForText("A rewind is already running", substring = true)
        compose.onNodeWithText(text(R.string.rewind_mode_chat)).performClick()
        compose.waitUntil(5_000) { closed() }
        assertEquals(2, host.asked.count { it == "commit:20:conversation" })
        assertEquals(fullText, host.text)
    }

    @Test
    fun anEmptyCandidateListSaysSo() {
        open(host(candidates = { RpcResult.Ok(RewindCandidates()) }))
        waitForText(text(R.string.rewind_no_candidates))
        compose.onNodeWithText(text(R.string.rewind_no_candidates)).assertIsDisplayed()
    }
}
