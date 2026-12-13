package com.labteto.dshmobile.ui.screens.main.commands

import com.labteto.dshmobile.R
import com.labteto.dshmobile.core.session.ChatBlock
import com.labteto.dshmobile.core.session.ConversationSnapshot
import com.labteto.dshmobile.core.session.UserMessageNode
import com.labteto.dshmobile.core.wire.RpcError
import com.labteto.dshmobile.core.wire.RpcResult
import com.labteto.dshmobile.core.wire.dto.PluginFiberPhase
import com.labteto.dshmobile.core.wire.dto.PluginInventoryEntry
import com.labteto.dshmobile.core.wire.dto.PluginInventorySnapshot
import com.labteto.dshmobile.core.wire.dto.RewindCandidate
import com.labteto.dshmobile.core.wire.dto.RewindCandidates
import com.labteto.dshmobile.core.wire.dto.RewindCommit
import com.labteto.dshmobile.core.wire.dto.RewindFileChange
import com.labteto.dshmobile.core.wire.dto.RewindFilePlan
import com.labteto.dshmobile.core.wire.dto.RewindFilesResult
import com.labteto.dshmobile.core.wire.dto.RewindPreview
import com.labteto.dshmobile.core.wire.dto.RewindWithdraw
import com.labteto.dshmobile.data.CommandOutcome
import com.labteto.dshmobile.ui.screens.main.technicalDisplay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The dsh-rewind picker against a scripted plugin: which route it asks, in what order, and what it
 * leaves in the composer. The routes are `dsh-rewind-plugin` 0.28's own, which is what answers on a
 * 0.3.0 host now that the plugin registers no host command.
 */
class RewindDecorationTest {

    /** A plugin answering each route from what it was given, recording what was asked. */
    private class ScriptedPlugin(
        var text: String = "",
        override val conversation: ConversationSnapshot?,
        private val preview: RpcResult<RewindPreview> = RpcResult.Ok(
            RewindPreview(headSeq = 30, withdraw = RewindWithdraw(FULL_TEXT)),
        ),
        private val commit: RpcResult<RewindCommit> = RpcResult.Ok(RewindCommit()),
    ) : CommandContext {
        val asked = mutableListOf<String>()
        override val draft: String get() = text
        override suspend fun run(line: String): CommandOutcome = error("the picker talks to the plugin's routes")
        override fun setDraft(text: String) { this.text = text }

        override suspend fun rewindCandidates(): RpcResult<RewindCandidates> =
            RpcResult.Ok(RewindCandidates(listOf(RewindCandidate(20, 1759900000000, PREVIEW)))).also {
                asked += "candidates"
            }

        override suspend fun rewindPreview(seq: Long): RpcResult<RewindPreview> =
            preview.also { asked += "preview:$seq" }

        override suspend fun rewindCommit(seq: Long, headSeq: Long, mode: String): RpcResult<RewindCommit> =
            commit.also { asked += "commit:$seq:$headSeq:$mode" }
    }

    private val spec = RewindDecoration.ui as CommandUiSpec.PopupSelect

    /** Open the picker, pick the one message, and let its mode step load. */
    private suspend fun modes(ctx: CommandContext): SelectStep {
        val message = spec.options(ctx).single()
        val loading = spec.onSelect(message, ctx) ?: error("picking a message opens the mode step")
        assertFalse("both waits for the impact preview", loading.options.single { it.id == MODE_BOTH }.enabled)
        return loading.load?.invoke() ?: error("the mode step loads the impact preview")
    }

    private fun SelectStep.option(id: String) = options.single { it.id == id }

    private fun host(
        draft: String = "",
        preview: RpcResult<RewindPreview> = RpcResult.Ok(
            RewindPreview(headSeq = 30, withdraw = RewindWithdraw(FULL_TEXT)),
        ),
        commit: RpcResult<RewindCommit> = RpcResult.Ok(RewindCommit()),
    ) = ScriptedPlugin(draft, conversation, preview, commit)

    /** A preview whose file half would restore one file and delete another. */
    private fun trackedFiles() = RpcResult.Ok(
        RewindPreview(
            headSeq = 30,
            withdraw = RewindWithdraw(FULL_TEXT),
            files = RewindFilePlan(
                available = true,
                changes = listOf(
                    RewindFileChange("src/A.kt", "restore"),
                    RewindFileChange("src/New.kt", "delete"),
                ),
            ),
        ),
    )

    private fun inventory(vararg entries: PluginInventoryEntry) = PluginInventorySnapshot(entries.toList())

    private fun entry(
        module: String = "dsh-rewind-plugin",
        enabled: Boolean = true,
        phase: PluginFiberPhase? = PluginFiberPhase.ACTIVE,
    ) = PluginInventoryEntry(entryId = "include:$module", moduleName = module, enabled = enabled, fiberPhase = phase)

    /** The host's command catalog no longer names the plugin, so its inventory entry decides. */
    @Test
    fun `the picker is offered by the plugin's own inventory entry`() {
        assertTrue(RewindDecoration.recognizes(inventory(entry())))
        assertFalse(RewindDecoration.recognizes(inventory(entry(enabled = false))))
        assertFalse(RewindDecoration.recognizes(inventory(entry(phase = PluginFiberPhase.FAILED))))
        assertFalse(RewindDecoration.recognizes(inventory(entry(module = "@deepseek-ai/dsh-client-ui-plan"))))
        assertFalse(RewindDecoration.recognizes(inventory()))
        assertFalse(RewindDecoration.recognizes(null))
    }

    /** The bare path rewinds to the latest message without asking, so the picker always opens instead. */
    @Test
    fun `the picker opens whatever the loaded history holds`() {
        assertTrue(RewindDecoration.available(null))
        assertTrue(RewindDecoration.available(ConversationSnapshot(sessionId = "s")))
    }

    @Test
    fun `a conversation-only rewind refills the composer with the whole message`() = runTest {
        val ctx = host()
        val step = modes(ctx)
        assertNull(step.onSelect(step.option(MODE_CONVERSATION)))
        assertEquals(listOf("candidates", "preview:20", "commit:20:30:conversation"), ctx.asked)
        assertEquals(FULL_TEXT, ctx.text)
    }

    @Test
    fun `a refill never replaces what the composer already holds`() = runTest {
        val ctx = host(draft = "something else")
        val step = modes(ctx)
        step.onSelect(step.option(MODE_CONVERSATION))
        assertEquals("something else", ctx.text)
    }

    @Test
    fun `restoring files asks first and lists what it would touch`() = runTest {
        val ctx = host(preview = trackedFiles())
        val confirm = modes(ctx).let { it.onSelect(it.option(MODE_BOTH)) } ?: error("both asks for confirmation")
        assertEquals(listOf("candidates", "preview:20"), ctx.asked)
        assertEquals(
            UiText.Lines(listOf(
                res(R.string.rewind_impact_restore, technicalDisplay("src/A.kt")),
                res(R.string.rewind_impact_delete, technicalDisplay("src/New.kt")),
            )),
            confirm.note,
        )
        assertNull(confirm.onSelect(confirm.option("confirm")))
        assertEquals("commit:20:30:both", ctx.asked.last())
        assertEquals(FULL_TEXT, ctx.text)
    }

    @Test
    fun `going back from the confirmation offers both modes again`() = runTest {
        val ctx = host(preview = trackedFiles())
        val confirm = modes(ctx).let { it.onSelect(it.option(MODE_BOTH)) }!!
        val back = confirm.onSelect(confirm.option("back"))!!
        assertEquals(listOf(MODE_CONVERSATION, MODE_BOTH), back.options.map { it.id })
        assertEquals(listOf("candidates", "preview:20"), ctx.asked)
    }

    @Test
    fun `no tracked changes withholds the file restore`() = runTest {
        val step = modes(host(preview = RpcResult.Ok(RewindPreview(headSeq = 30, withdraw = RewindWithdraw(FULL_TEXT)))))
        assertEquals(listOf(MODE_CONVERSATION), step.options.map { it.id })
        assertEquals(res(R.string.rewind_no_changes), step.note)
    }

    @Test
    fun `a refused rewind is reported and leaves the composer alone`() = runTest {
        val ctx = host(commit = RpcResult.Err(RpcError("turn-running", "A turn is running for this session.")))
        val step = modes(ctx)
        try {
            step.onSelect(step.option(MODE_CONVERSATION))
            fail("a refused rewind must not close the sheet")
        } catch (e: CommandUiException) {
            assertEquals("A turn is running for this session.".ui(), e.text)
        }
        assertEquals("", ctx.text)
    }

    /** The conversation half may have gone through; the file half says why it did not. */
    @Test
    fun `a file restore the plugin refuses keeps its reason`() = runTest {
        val ctx = host(
            preview = trackedFiles(),
            commit = RpcResult.Ok(RewindCommit(files = RewindFilesResult(applied = false, reason = "head-changed"))),
        )
        val confirm = modes(ctx).let { it.onSelect(it.option(MODE_BOTH)) }!!
        try {
            confirm.onSelect(confirm.option("confirm"))
            fail("a refused file restore must not read as done")
        } catch (e: CommandUiException) {
            assertEquals("head-changed".ui(), e.text)
        }
    }

    /** A pick that lands before the sheet's own preview load still commits on a real head. */
    @Test
    fun `a pick before the preview lands asks for one itself`() = runTest {
        val ctx = host()
        val loading = spec.onSelect(spec.options(ctx).single(), ctx)!!
        assertNull(loading.onSelect(loading.option(MODE_CONVERSATION)))
        assertEquals(listOf("candidates", "preview:20", "commit:20:30:conversation"), ctx.asked)
        assertEquals(FULL_TEXT, ctx.text)
    }

    /**
     * Holding a bubble has already picked the message, so the flow skips the candidate list: the
     * first thing asked for is the preview, and the rewind still refills the composer in full.
     */
    @Test
    fun `a held message opens at the mode step and rewinds to that message`() = runTest {
        val ctx = host(preview = trackedFiles())
        val loading = RewindDecoration.fromMessage(ctx, 20, FULL_TEXT)
        // The title folds and cuts the message the way the plugin's candidate preview does.
        assertEquals(res(R.string.rewind_to, FULL_TEXT.replace("\n", " ").take(80).ui()), loading.title)
        val step = loading.load?.invoke() ?: error("the mode step loads the impact preview")
        assertEquals(listOf(MODE_CONVERSATION, MODE_BOTH), step.options.map { it.id })
        assertNull(step.onSelect(step.option(MODE_CONVERSATION)))
        assertEquals(listOf("preview:20", "commit:20:30:conversation"), ctx.asked)
        assertEquals(FULL_TEXT, ctx.text)
    }

    @Test
    fun `a held message with no text still names itself`() {
        val step = RewindDecoration.fromMessage(host(), 20, "  ")
        assertEquals(res(R.string.rewind_to, res(R.string.rewind_no_text)), step.title)
    }

}

/** Longer than the candidate preview's 80 characters, and on two lines. */
private const val FULL_TEXT = "Refactor the parser so it handles nested quotes,\nthen rerun every test in the module and report what failed."
private const val PREVIEW = "Refactor the parser so it handles nested quotes, then rerun every test in the m…"

private val conversation = ConversationSnapshot(
    sessionId = "s",
    nodes = listOf(UserMessageNode(20, "m20", listOf(ChatBlock("text", FULL_TEXT)), "user")),
)

private const val MODE_CONVERSATION = "conversation"
private const val MODE_BOTH = "both"
