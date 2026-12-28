package com.labteto.dshmobile.ui.screens.main

import com.labteto.dshmobile.core.session.AssistantMessageNode
import com.labteto.dshmobile.core.session.ChatBlock
import com.labteto.dshmobile.core.session.ChatNode
import com.labteto.dshmobile.core.session.CommandNode
import com.labteto.dshmobile.core.session.CompactionNode
import com.labteto.dshmobile.core.session.DeveloperMessageNode
import com.labteto.dshmobile.core.session.GoalNode
import com.labteto.dshmobile.core.session.OtherNode
import com.labteto.dshmobile.core.session.PlanModeNode
import com.labteto.dshmobile.core.session.PtcDispatchNode
import com.labteto.dshmobile.core.session.RetryNode
import com.labteto.dshmobile.core.session.REWIND_SOURCE_KIND
import com.labteto.dshmobile.core.session.RewindCuts
import com.labteto.dshmobile.core.session.SubagentNode
import com.labteto.dshmobile.core.session.TitleNode
import com.labteto.dshmobile.core.session.TodoNode
import com.labteto.dshmobile.core.session.ToolCallNode
import com.labteto.dshmobile.core.session.ToolResultNode
import com.labteto.dshmobile.core.session.TurnEndNode
import com.labteto.dshmobile.core.session.TurnErrorNode
import com.labteto.dshmobile.core.session.TurnStartNode
import com.labteto.dshmobile.core.session.UserMessageNode
import com.labteto.dshmobile.core.session.WorkflowNode
import kotlinx.serialization.json.JsonObject

/**
 * Whether [ChatNodeItem] draws anything for this node.
 *
 * The transcript spaces its rows with `Arrangement.spacedBy`, which does not care that an item is
 * zero-height: a node that renders nothing still costs a gap. A single turn folds into twenty-odd
 * of them — turn and step boundaries, request headers, tool results (drawn inside their call's
 * card), assistant chunks — and the gaps stack into a blank band at the top of the viewport. So
 * they are filtered out of the list rather than emitted and hidden.
 *
 * The `when` is exhaustive against [ChatNode] on purpose: a new node type is a compile error here,
 * which is the only thing keeping this in step with [ChatNodeItem]'s own dispatch.
 */
/**
 * The text a user turn renders in its bubble.
 *
 * Shared by [rendersContent] and [ChatNodeItem] so the two cannot disagree about whether a turn has
 * anything to show — a node judged renderable but drawing nothing costs a gap in the transcript, and
 * one judged empty but holding text loses the message.
 *
 * `"unknown"` blocks carrying text count: a harness build that labels a block something this client
 * has not seen should still put the user's words on screen rather than drop them.
 */
internal fun UserMessageNode.displayText(): String = blocks
    .filter { it.kind == "text" || (it.kind == "unknown" && it.text != null) }
    .joinToString("\n") { it.text.orEmpty() }
    .ifBlank { previewText }

/** The list filter and renderer share the provisional-tool rule to avoid hiding or duplicating it. */
internal fun AssistantMessageNode.showsToolPreview(
    block: ChatBlock,
    running: Boolean,
    knownToolCallIds: Set<String>,
): Boolean = streaming && running && !interrupted && block.kind == "tool-call" &&
    block.toolCallId !in knownToolCallIds

internal fun renderableChatNodes(nodes: List<ChatNode>, running: Boolean): List<ChatNode> {
    val knownToolCallIds = nodes.filterIsInstance<ToolCallNode>().mapTo(mutableSetOf()) { it.callId }
    // What a rewind withdrew. The harness still serves those events; the browser hides them from
    // the command ledger, and so does this. The marker the rewind appended stays, drawn as a
    // divider rather than an empty user bubble.
    val cut = RewindCuts.hiddenSeqs(nodes)
    // A reader's command draws one system line from its `command/run`; the `command/done` that
    // settles it is told inside that line, so it must not draw a second row.
    val folded = foldedCommandDones(nodes)
    return nodes.filter { node ->
        node.sourceSeq !in cut && node.seq !in folded &&
            ((node is UserMessageNode && node.isRewindMarker) || node.rendersContent(running, knownToolCallIds))
    }
}

/** The `(empty message)` row `dsh-rewind` appends to mark where the conversation was cut back to. */
internal val UserMessageNode.isRewindMarker: Boolean get() = sourceKind == REWIND_SOURCE_KIND

internal fun ChatNode.rendersContent(
    running: Boolean = false,
    knownToolCallIds: Set<String> = emptySet(),
): Boolean = when (this) {
    // Structure, not content.
    is TurnStartNode -> false
    // Rendered inside the matching call's card.
    is ToolResultNode -> false
    // Rendered under the call that dispatched it (PtcSubCalls); a top-level row would be the same
    // dispatch twice, and as a row it would also cut the run of work it belongs to.
    is PtcDispatchNode -> false
    // Only an unclean ending says anything; a completed turn is the frame. Kinds [ChatNodeItem]
    // draws nothing for (harness 0.1.7's `forked`, or one this build has never seen) cost a gap.
    is TurnEndNode -> reasonKind in DRAWN_TURN_END_KINDS
    // Filter machine noise before grouping, so a hidden row cannot split a run of work.
    is OtherNode -> drawsInTranscript()

    // Content that can still fold to nothing.
    is UserMessageNode -> blocks.any { it.kind == "image" } || displayText().isNotBlank()
    is AssistantMessageNode -> interrupted || blocks.any { block ->
        when (block.kind) {
            // Before the durable call arrives, the provisional block is the argument preview.
            "tool-call" -> showsToolPreview(block, running, knownToolCallIds)
            "tool-result" -> false
            "text" -> !block.text.isNullOrBlank()
            // A settled empty block is nothing; a live one is the Thinking row before its first token.
            "reasoning" -> !block.text.isNullOrBlank() || (streaming && running && !interrupted)
            "image" -> true
            else -> block.text != null
        }
    }
    is TodoNode -> parseTodos(todos) != null
    is GoalNode -> parseGoal(data) != null
    is WorkflowNode -> data is JsonObject
    is DeveloperMessageNode -> addedTools.isNotEmpty() || removedTools.isNotEmpty()

    // Always draws.
    is ToolCallNode -> true
    is PlanModeNode -> true
    is CompactionNode -> drawsInTranscript()
    is RetryNode -> true
    is TurnErrorNode -> true
    is CommandNode -> true
    // Session naming is already reflected in the top bar, not an assistant reply.
    is TitleNode -> false
    is SubagentNode -> true
}

/**
 * Whether the transcript draws an [OtherNode].
 *
 * Only recognised machine noise stays out: structural bookkeeping, job lifecycle records and the
 * translator's request/result records. Unknown types, including plugin records, stay visible even
 * when the harness marks them `ignorable`; that marker never overrides this fork's compatibility
 * contract. Visibility is not a fold boundary: an unknown record still joins the surrounding work
 * by default (see [isDefaultRunMember]). Shared by [rendersContent] and [ChatNodeItem] so filtering
 * also removes hidden grouping boundaries. Trajectory still reads every record from the journal.
 */
internal fun OtherNode.drawsInTranscript(): Boolean =
    !isStructuralEventType(type) && type !in TRANSCRIPT_PLUGIN_NOISE_TYPES

private val TRANSCRIPT_PLUGIN_NOISE_TYPES = setOf(
    "plugin:translator/request",
    "plugin:translator/result",
)

/** The compaction event type that carries the summary, the only one with anything to read. */
internal const val COMPACTION_SUMMARY_KIND = "compaction/summary"

/**
 * Whether the transcript draws a [CompactionNode].
 *
 * One compaction is several events: `compaction/start` and `compaction/end` bracket it (they share
 * a `compactionId`) and `compaction/summary` between them holds the text; a model-free
 * `compaction/prune` has no text at all. Drawing every one of them put three look-alike
 * "Compacted: Summary" rows in the transcript per compaction, two of them empty, plus another empty
 * one per prune. Only the summary draws, so a compaction is one row, as in the harness's own client.
 *
 * A `compaction/end` that carries an `error` stays out too. Nothing in this build reports an
 * automatic compaction that failed, but the row it used to draw said "Compacted", which was untrue,
 * and a `/compact` that fails already says so in its own system line.
 *
 * The nodes themselves stay in the fold, so the journal and Trajectory still have every event.
 */
internal fun CompactionNode.drawsInTranscript(): Boolean = kind == COMPACTION_SUMMARY_KIND

/** The `turn/end` reasons [ChatNodeItem] draws something for. */
internal val DRAWN_TURN_END_KINDS = setOf("aborted", "interrupted", "error", "max-tokens")
