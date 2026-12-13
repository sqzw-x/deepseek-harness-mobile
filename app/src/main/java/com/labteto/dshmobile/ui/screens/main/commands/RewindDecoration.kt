package com.labteto.dshmobile.ui.screens.main.commands

import com.labteto.dshmobile.R
import com.labteto.dshmobile.core.session.ConversationSnapshot
import com.labteto.dshmobile.core.session.UserMessageNode
import com.labteto.dshmobile.core.wire.RpcResult
import com.labteto.dshmobile.core.wire.dto.PluginFiberPhase
import com.labteto.dshmobile.core.wire.dto.PluginInventorySnapshot
import com.labteto.dshmobile.core.wire.dto.RewindCandidate
import com.labteto.dshmobile.core.wire.dto.RewindModes
import com.labteto.dshmobile.core.wire.dto.RewindPreview
import com.labteto.dshmobile.ui.screens.main.technicalDisplay
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException

/**
 * The phone's port of `dsh-rewind-plugin/lib/client.js`'s picker.
 *
 * The plugin used to ship a host command for this. From release 0.28 it registers plain HTTP
 * routes instead — `/api/dsh-rewind/candidates`, `.../v1/preview`, `.../v1/commit` — and the host's
 * command catalog no longer names it, so the picker is gated on the plugin being mounted and talks
 * to those routes directly.
 *
 * The flow is the web popover's: list the messages, and on a pick offer *conversation only* /
 * *conversation and code*. The second one is previewed and confirmed against the files it would
 * restore or delete before anything is touched. A preview also returns the head it was computed
 * on, and the commit echoes it back: a conversation that moved in between is refused rather than
 * cut at a head the reader never saw.
 */
object RewindDecoration : CommandDecoration {
    override val names = setOf("rewind", "undo")

    /**
     * The module whose routes answer this port. Upstream a decoration arrives with its plugin's own
     * client bundle, so it never exists without the plugin; a port built into the app recognises
     * the plugin from the host's inventory instead. A failed fiber is asked for nothing: every pick
     * would error, so the picker is not offered at all.
     */
    override fun recognizes(plugins: PluginInventorySnapshot?): Boolean =
        plugins?.entries?.any {
            it.moduleName == PLUGIN_MODULE && it.enabled && it.fiberPhase != PluginFiberPhase.FAILED
        } == true

    /**
     * Always, on this client. Upstream offers the picker only while the browser's chat holds a
     * reachable user message, and otherwise lets the bare command through to fail with "no user
     * messages". The phone holds one page of history, which a single long turn can fill, so that
     * test would hand a session that does have messages to the bare command — and the plugin's bare
     * path rewinds to the latest one without asking. The host's candidate list decides instead, and
     * an empty one says so in the sheet.
     */
    override fun available(conversation: ConversationSnapshot?): Boolean = true

    override val ui: CommandUiSpec = CommandUiSpec.PopupSelect(
        options = { ctx -> candidates(ctx).map { it.option() } },
        onSelect = { option, ctx ->
            val seq = option.id.toLongOrNull() ?: return@PopupSelect null
            modeStep(ctx, seq, option.label)
        },
        empty = res(R.string.rewind_no_candidates),
    )

    private fun RewindCandidate.option() = SelectOption(
        id = seq.toString(),
        label = if (preview.isBlank()) res(R.string.rewind_no_text) else preview.ui(),
        badge = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(time)),
    )

    private suspend fun candidates(ctx: CommandContext): List<RewindCandidate> =
        when (val result = ctx.rewindCandidates()) {
            is RpcResult.Ok -> result.value.candidates
            is RpcResult.Err -> throw CommandUiException(result.error.message.ui())
        }

    /**
     * The flow for one message picked outside the sheet, by holding its bubble: it starts at the
     * mode step, as a pick from the candidate list would. Whether the host can reach the message is
     * still the plugin's call; a refusal shows in the sheet, the same as one after a list pick.
     */
    fun fromMessage(ctx: CommandContext, seq: Long, preview: String): SelectStep =
        modeStep(
            ctx,
            seq,
            if (preview.isBlank()) res(R.string.rewind_no_text)
            else preview.lineSequence().joinToString(" ").take(PREVIEW_CHARS).ui(),
        )

    /**
     * Step two: chat-only, or chat and files. The impact of the file restore is fetched while the
     * step is open, exactly as the web popover does, so the "both" row is offered only when there
     * is something to restore — or withheld, with the reason, when there is not.
     */
    private fun modeStep(ctx: CommandContext, seq: Long, label: UiText): SelectStep {
        val title = res(R.string.rewind_to, label)
        val chat = SelectOption(MODE_CONVERSATION, res(R.string.rewind_mode_chat), res(R.string.rewind_mode_chat_hint))
        val checking = SelectOption(MODE_BOTH, res(R.string.rewind_mode_both), res(R.string.rewind_checking), enabled = false)
        // The preview the confirmation was built from. A pick that arrives before the sheet's own
        // load finishes fetches one here, so a commit always has the head it has to echo back.
        var previewed: RewindPreview? = null
        suspend fun preview(): RewindPreview = previewed ?: when (val result = ctx.rewindPreview(seq)) {
            is RpcResult.Ok -> result.value.also { previewed = it }
            is RpcResult.Err -> throw CommandUiException(result.error.message.ui())
        }
        val chatOnly: suspend (SelectOption) -> SelectStep? = { option ->
            if (option.id == MODE_CONVERSATION) rewind(ctx, seq, preview(), MODE_CONVERSATION) else null
        }
        return SelectStep(
            title = title,
            options = listOf(chat, checking),
            onSelect = chatOnly,
            load = {
                try {
                    val files = preview().files
                    val restores = files?.changes?.filter { it.action == ACTION_RESTORE }?.map { it.path }.orEmpty()
                    val deletes = files?.changes?.filter { it.action == ACTION_DELETE }?.map { it.path }.orEmpty()
                    if (restores.isEmpty() && deletes.isEmpty()) {
                        SelectStep(title, listOf(chat), res(R.string.rewind_no_changes), onSelect = chatOnly)
                    } else {
                        val impact = UiText.Lines(
                            restores.map { res(R.string.rewind_impact_restore, technicalDisplay(it)) } +
                                deletes.map { res(R.string.rewind_impact_delete, technicalDisplay(it)) },
                        )
                        val both = SelectOption(MODE_BOTH, res(R.string.rewind_mode_both), res(R.string.rewind_mode_both_hint))
                        fun modes(): SelectStep = SelectStep(title, listOf(chat, both), onSelect = { option ->
                            if (option.id == MODE_BOTH) {
                                confirmStep(
                                    title = title,
                                    impact = impact,
                                    back = ::modes,
                                    commit = { rewind(ctx, seq, preview(), MODE_BOTH) },
                                )
                            } else {
                                chatOnly(option)
                            }
                        })
                        modes()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    SelectStep(title, listOf(chat), res(R.string.rewind_impact_failed, e.message ?: e.toString()), onSelect = chatOnly)
                }
            },
        )
    }

    /**
     * Step three, for files only: what the restore would touch, before it touches anything. The web
     * popover asks the same — a file restore deletes and overwrites workspace files, and on a phone
     * the row for it sits right under the conversation-only one.
     */
    private fun confirmStep(
        title: UiText,
        impact: UiText,
        back: () -> SelectStep,
        commit: suspend () -> SelectStep?,
    ): SelectStep {
        val confirm = SelectOption(CONFIRM, res(R.string.rewind_confirm), res(R.string.rewind_mode_both_hint))
        val goBack = SelectOption(BACK, res(R.string.common_back))
        return SelectStep(title, listOf(confirm, goBack), impact, onSelect = { option ->
            if (option.id == CONFIRM) commit() else back()
        })
    }

    /**
     * Run the rewind, then do what upstream does after one: put the withdrawn message back in the
     * composer so it can be edited and resent. A commit the plugin refuses throws, and the sheet
     * shows why.
     */
    private suspend fun rewind(ctx: CommandContext, seq: Long, preview: RewindPreview, mode: String): SelectStep? {
        when (val result = ctx.rewindCommit(seq, preview.headSeq, mode)) {
            is RpcResult.Ok -> {
                val files = result.value.files
                // The conversation half may have gone through; the files half reports its own
                // refusal (most often `head-changed`) where the reader can see it.
                if (files != null && !files.applied) throw CommandUiException((files.reason ?: REWIND_REFUSED).ui())
            }
            is RpcResult.Err -> throw CommandUiException(result.error.message.ui())
        }
        fillComposer(ctx, seq, preview.withdraw?.text.orEmpty())
        return null
    }

    /**
     * Put the withdrawn message back in the composer: the preview carries its whole text, and the
     * loaded page is the fallback for a message outside it. Only into an empty composer, as
     * upstream leaves alone one the reader has started.
     */
    private fun fillComposer(ctx: CommandContext, seq: Long, withdrawn: String) {
        val local = (ctx.conversation?.nodes?.firstOrNull { it.seq == seq } as? UserMessageNode)
            ?.blocks?.filter { it.kind == "text" }?.joinToString("") { it.text.orEmpty() }
        val text = withdrawn.ifBlank { local.orEmpty() }
        if (text.isNotBlank() && ctx.draft.isBlank()) ctx.setDraft(text)
    }

    /** The plugin's own preview length, so a held message's title reads like a listed one's. */
    private const val PREVIEW_CHARS = 80
    private const val PLUGIN_MODULE = "dsh-rewind-plugin"
    private const val ACTION_RESTORE = "restore"
    private const val ACTION_DELETE = "delete"
    private const val MODE_CONVERSATION = RewindModes.CONVERSATION
    private const val MODE_BOTH = RewindModes.BOTH
    private const val CONFIRM = "confirm"
    private const val BACK = "back"
    private const val REWIND_REFUSED = "rewind-refused"
}
