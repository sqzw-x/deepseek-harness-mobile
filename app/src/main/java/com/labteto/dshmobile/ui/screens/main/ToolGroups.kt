package com.labteto.dshmobile.ui.screens.main

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import com.labteto.dshmobile.ui.components.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.R
import com.labteto.dshmobile.core.session.*
import com.labteto.dshmobile.ui.components.FeatherIcons
import com.labteto.dshmobile.ui.components.formatDurationMs
import com.labteto.dshmobile.ui.theme.DsShapes
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType
import androidx.compose.ui.res.pluralStringResource

internal sealed interface TranscriptRow {
    val seq: Long
    data class Message(val node: ChatNode) : TranscriptRow { override val seq get() = node.seq }

    /**
     * A run of consecutive work: tool calls, the reasoning the model wrote between them, and the
     * context the harness injected for that work.
     *
     * The model's own answer is the boundary — a message carrying text is what the reader came for,
     * and it stays on screen while everything it took to produce it folds into one row above it.
     */
    data class Activity(val items: List<ChatNode>) : TranscriptRow { override val seq get() = items.first().seq }

    data class Context(val nodes: List<ChatNode>) : TranscriptRow { override val seq get() = nodes.first().seq }

    /**
     * What a turn did before it answered, folded into one row.
     *
     * The prompt stays visible above this and the reply below it; the reasoning panels and tool
     * groups in between are one tap away instead of a wall of collapsed headers. See
     * [foldProcessRows] for exactly what gets folded.
     */
    data class Process(val rows: List<TranscriptRow>, val steps: Int) : TranscriptRow {
        override val seq get() = rows.first().seq
    }
}

/**
 * Original event sequence for chronological comparisons, separate from a row's lazy identity.
 * [splitReasoning] gives a thought the negated sequence of its answer so their keys cannot collide;
 * it still belongs to that answer's turn and rewind range, not before the start of the session.
 */
internal val ChatNode.sourceSeq: Long
    get() = if (this is AssistantMessageNode && seq < 0) -seq else seq

/** A group's place in the log is its first member's original event, never its synthetic key. */
internal val TranscriptRow.sourceSeq: Long
    get() = when (this) {
        is TranscriptRow.Message -> node.sourceSeq
        is TranscriptRow.Activity -> items.first().sourceSeq
        is TranscriptRow.Context -> nodes.first().sourceSeq
        is TranscriptRow.Process -> rows.first().sourceSeq
    }

/**
 * Whether a node is part of a run of work rather than something the reader came to read.
 *
 * A tool call is work by definition. An assistant message is work when it holds nothing but that
 * work — reasoning, or the arguments of a call still being written — and says nothing of its own:
 * no text, and nothing to look at either, because an image or a file chip folded into a collapsed
 * row is content the reader would have to go looking for.
 */
internal fun isActivityNode(node: ChatNode): Boolean = when (node) {
    is ToolCallNode -> true
    is AssistantMessageNode -> node.blocks.none { it.isAnswerContent() } && node.blocks.any { it.isWork() }
    else -> false
}

private fun ChatBlock.isAnswerContent(): Boolean = when (kind) {
    "text" -> !text.isNullOrBlank()
    "image", "file" -> true
    else -> false
}

private fun ChatBlock.isWork(): Boolean = kind == "reasoning" || kind == "tool-call"

/** Whether a message carries something the reader came to read, rather than only its own work. */
internal fun AssistantMessageNode.hasAnswerContent(): Boolean = blocks.any { it.isAnswerContent() }

/** The thinking in a message: always part of a run, never part of the answer ([splitReasoning]). */
internal fun AssistantMessageNode.thoughtBlocks(): List<ChatBlock> =
    blocks.filter { it.kind == "reasoning" && !it.text.isNullOrBlank() }

/**
 * Move the thinking out of a message that also carries the answer.
 *
 * The model thinks and then writes in one message, and this client used to draw both: an answer
 * arrived with a thought disclosure of its own above it. The browser never shows a thought outside
 * the run it belongs to, and this now matches it — the thinking becomes a work node of its own,
 * which the run above absorbs and counts, and the answer keeps everything else.
 *
 * That node takes the **negated seq** of its message: it is not an event, so nothing may treat it as
 * one (a message with no answer in it offers no actions), while a run keyed on it stays stable as
 * the answer streams. A message with nothing to move, or nothing left to answer with, stays whole.
 */
internal fun splitReasoning(nodes: List<ChatNode>): List<ChatNode> = nodes.flatMap { node ->
    if (node !is AssistantMessageNode) return@flatMap listOf(node)
    val (thoughts, answer) = node.blocks.partition { it.kind == "reasoning" && !it.text.isNullOrBlank() }
    if (thoughts.isEmpty() || !answer.any { it.isAnswerContent() }) return@flatMap listOf(node)
    // The thought is settled by construction: a later block of the same message already followed it.
    listOf(
        node.copy(seq = -node.seq, blocks = thoughts, streaming = false),
        node.copy(blocks = answer),
    )
}

/**
 * Whether a node is context the harness injected rather than something a person said.
 *
 * Injected context belongs to the work it was injected for, so the grouping buffers it and lets the
 * run that follows carry it — see [groupToolRows].
 */
internal fun isInjectedContextNode(node: ChatNode): Boolean = when (node) {
    // Context the reader did not type. A rewind marker is the one user row that is not a turn: it
    // divides the transcript where the conversation was cut back to, and it stays a row of its own.
    is UserMessageNode -> node.isInjectedContext && !node.isRewindMarker
    // A change to the model's tool set is context too; the app already labels it as such.
    is DeveloperMessageNode -> true
    is OtherNode -> node.type in CONTEXT_EVENT_TYPES
    else -> false
}

/**
 * Machinery that rides inside a run that is already open.
 *
 * A retry, an image the host dropped from context, a note that a teammate's message was delivered:
 * none of it is a step the reader asked to read, and each one used to end the run it landed in. A
 * turn that hit two such notices came out as three collapsed blocks — the last of them often no
 * more than a single thought, which is what made this visible. With no run open there is nothing to
 * ride in, so the node stays an ordinary row.
 */
internal fun isRunAttachment(node: ChatNode): Boolean = when (node) {
    is RetryNode -> true
    is OtherNode -> node.type in ATTACHMENT_EVENT_TYPES
    else -> false
}

/**
 * Whether an event without its own reader-facing presentation belongs inside the work around it.
 *
 * The separators are a whitelist. Only an event this build knows the reader came to see — a reply,
 * a command, a compaction, a deliverable — gets a row of its own; everything else, including new
 * plugin records and event types from a newer host, rides in the current run. The desktop group
 * tree expresses the same default by leaving an unknown node's position unset, which joins the
 * surrounding step run. Visibility is unchanged: the raw event is still drawn when that run is
 * expanded, and the journal and Trajectory still retain it.
 */
internal fun isDefaultRunMember(node: ChatNode): Boolean =
    node is OtherNode && node.type !in STANDALONE_EVENT_TYPES

/** Passthrough types that are context rather than work (see `EventClassification.PASSTHROUGH`). */
private val CONTEXT_EVENT_TYPES = setOf("system/message", "request/context")

/** Passthrough types that describe the machinery and never carry the reader's own content. */
private val ATTACHMENT_EVENT_TYPES = setOf(
    "image/offload",
    "team/member",
    "team/task",
    "team/message/queued",
    "team/message/delivered",
)

/** Event types with a known standalone presentation, so they remain visible fold boundaries. */
private val STANDALONE_EVENT_TYPES = setOf(
    "workspace/changes",
    "deliverables/presented",
)

/**
 * Group adjacent work into one row, and anything the harness injected for that work into the same
 * row; context with no work to belong to gets a row of its own. Order is preserved: a row's `seq`
 * is its first member's.
 */
internal fun groupToolRows(nodes: List<ChatNode>): List<TranscriptRow> {
    val rows = mutableListOf<TranscriptRow>()
    val activity = mutableListOf<ChatNode>()
    fun flush() {
        if (activity.isNotEmpty()) {
            rows.add(TranscriptRow.Activity(activity.toList()))
            activity.clear()
        }
    }
    // Context waiting for the work it was injected for. A turn opens with a few of these — the time,
    // the workspace instructions, the skill catalog — and they belong inside the run that follows
    // rather than above it as a row of their own: the reader came for the turn's result.
    val contexts = mutableListOf<ChatNode>()
    fun flushContext() {
        if (contexts.isNotEmpty()) {
            rows.add(TranscriptRow.Context(contexts.toList()))
            contexts.clear()
        }
    }
    nodes.forEach {
        when {
            isActivityNode(it) -> {
                activity.addAll(contexts)
                contexts.clear()
                activity.add(it)
            }
            isInjectedContextNode(it) -> if (activity.isNotEmpty()) activity.add(it) else contexts.add(it)
            isRunAttachment(it) -> if (activity.isNotEmpty()) {
                activity.add(it)
            } else {
                flushContext()
                rows.add(TranscriptRow.Message(it))
            }
            // A record this build does not know how to present is not a reason to cut a run of
            // work into several folded blocks. It waits with the injected context and joins the
            // next run, or keeps one context disclosure when no work follows it.
            isDefaultRunMember(it) -> if (activity.isNotEmpty()) activity.add(it) else contexts.add(it)
            else -> {
                flush()
                flushContext()
                rows.add(TranscriptRow.Message(it))
            }
        }
    }
    flush()
    flushContext()
    return rows
}

/**

 * Fold the work a turn did before it answered into one [TranscriptRow.Process].
 *
 * Collapsed, a step still costs a row. A turn that thinks, reads four files, thinks again and then
 * answers therefore leaves a stack of collapsed headers between the prompt and the reply — folded
 * ones, but on a phone that stack still fills the screen. Everything between the turn's prompt and
 * the message the turn settled on belongs to one row instead: prompt, folded process, answer.
 *
 * [turnStarts] is the session's `turn/start` sequences, ascending. They are read from the unfiltered
 * nodes because a turn start draws no row of its own, so the rows alone cannot say where a turn
 * begins.
 *
 * Two turns are left alone on purpose. A turn with no settled reply has nothing to fold against. And
 * the last turn is skipped while [running], because its steps are happening in front of the reader
 * rather than behind an answer.
 */
internal fun foldProcessRows(
    rows: List<TranscriptRow>,
    turnStarts: List<Long>,
    running: Boolean = false,
): List<TranscriptRow> {
    if (rows.isEmpty() || turnStarts.isEmpty()) return rows
    val folded = mutableListOf<TranscriptRow>()
    var index = 0
    while (index < rows.size) {
        val turn = turnIndexOf(rows[index].sourceSeq, turnStarts)
        var end = index + 1
        while (end < rows.size && turnIndexOf(rows[end].sourceSeq, turnStarts) == turn) end++
        val slice = rows.subList(index, end)
        val isLast = end >= rows.size
        folded += if (turn < 0 || (running && isLast)) slice else foldTurnProcess(slice)
        index = end
    }
    return folded
}

/** Which turn a sequence belongs to, or -1 for events before the first `turn/start`. */
private fun turnIndexOf(seq: Long, turnStarts: List<Long>): Int {
    var low = 0
    var high = turnStarts.size - 1
    var found = -1
    while (low <= high) {
        val mid = (low + high) / 2
        if (turnStarts[mid] <= seq) { found = mid; low = mid + 1 } else high = mid - 1
    }
    return found
}

/** One turn's rows, with the stretch between its prompt and its answer folded. */
private fun foldTurnProcess(rows: List<TranscriptRow>): List<TranscriptRow> {
    val promptIndex = rows.indexOfFirst { row ->
        val node = (row as? TranscriptRow.Message)?.node
        node is UserMessageNode && !node.isInjectedContext && !node.isRewindMarker
    }
    if (promptIndex < 0) return rows
    // The last message with text is the answer; anything the turn wrote earlier was narration on the
    // way to it, which is exactly what the fold is for.
    val answerIndex = rows.indexOfLast { row ->
        val node = (row as? TranscriptRow.Message)?.node
        node is AssistantMessageNode && !node.streaming && node.plainText.isNotBlank()
    }
    if (answerIndex <= promptIndex) return rows
    val folded = mutableListOf<TranscriptRow>()
    folded += rows.subList(0, promptIndex + 1)
    var run = mutableListOf<TranscriptRow>()
    fun flush() {
        if (run.isEmpty()) return
        folded += if (run.size > 1) {
            val steps = run.sumOf { row ->
                // A run of work counts by what it did: each call it ran, and each stretch of
                // thinking between them. A run that only framed the turn is still one step.
                when (row) {
                    is TranscriptRow.Activity -> row.items
                        .count { it is ToolCallNode || it is AssistantMessageNode }
                        .coerceAtLeast(1)
                    else -> 1
                }
            }
            TranscriptRow.Process(run.toList(), steps)
        } else {
            run.first()
        }
        run = mutableListOf()
    }
    for (index in promptIndex + 1 until answerIndex) {
        val row = rows[index]
        // Injected context is its own disclosure with its own header. Burying it inside the fold
        // would hide a control the reader may want on its own.
        //
        // A user message is never a step either. Steering lands inside the running turn, not in a
        // turn of its own, so a reader who corrected the agent halfway would find their own words
        // folded away, and the history sheet's jump to them would land on nothing. The fold splits
        // around it instead: what led up to the correction, the correction, what followed it.
        //
        // Nor is a command the reader ran. It is their action, told as its own line; folded into
        // the process it would sit among the agent's steps, which is what the line is there to
        // tell apart. Picking a permission while a turn runs lands it inside that turn.
        val keep = row is TranscriptRow.Context ||
            (row as? TranscriptRow.Message)?.node.let { it is UserMessageNode || (it is CommandNode && it.isRun) }
        if (keep) { flush(); folded += row } else run += row
    }
    flush()
    folded += rows.subList(answerIndex, rows.size)
    return folded
}

/**
 * Whether a run still has work in flight.
 *
 * Only the tail can be unfinished: an earlier step that never settled would have ended the turn. A
 * call is unfinished while it has no result, and a message while it is *still arriving*. A thought
 * that already settled is work that finished — narrating it as "thinking…" left a finished run
 * looking stuck for as long as the turn lasted, which is exactly what a settled reasoning tail does.
 */
internal fun runIsLive(items: List<ChatNode>, results: Map<String, ToolResultNode>, running: Boolean): Boolean {
    if (!running) return false
    return when (val tail = items.lastOrNull()) {
        is ToolCallNode -> tail.callId !in results
        is AssistantMessageNode -> tail.streaming
        // A retry is a wait, not a stall: the provider answered, and the same call goes out again.
        is RetryNode -> true
        else -> false
    }
}

/**
 * One run of work, as a single line until the reader asks for more.
 *
 * Collapsed is the default and stays the default: the model can think and call tools for minutes,
 * and a transcript that prints all of it buries the answer that eventually arrives. Opening it
 * shows the individual steps, each still folded — the run is a table of contents, not a firehose.
 */

@Composable
internal fun ActivityGroupRow(items: List<ChatNode>, context: ChatNodeContext) {
    var expanded by remember(items.first().seq) { mutableStateOf(false) }
    val colors = DsTheme.colors
    val results = context.nodes.filterIsInstance<ToolResultNode>().associateBy { it.callId }
    val calls = items.filterIsInstance<ToolCallNode>()
    val thoughts = items.filterIsInstance<AssistantMessageNode>().sumOf { node ->
        node.blocks.count { it.kind == "reasoning" && !it.text.isNullOrBlank() }
    }
    val failed = calls.count { results[it.callId]?.isError == true }
    val runningCall = (items.last() as? ToolCallNode)?.takeIf { it.callId !in results }
    val running = runIsLive(items, results, context.running)
    val starts = items.mapNotNull { context.eventTimes[it.seq] }
    val ends = calls.mapNotNull { results[it.callId]?.let { r -> context.eventTimes[r.seq] } }
    val elapsed = if (starts.isNotEmpty() && ends.isNotEmpty()) (ends.max() - starts.min()).coerceAtLeast(0) else null

    Column(
        Modifier.fillMaxWidth().clip(DsShapes.block).background(colors.bgLayer1)
            .border(1.dp, colors.borderL2, DsShapes.block),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 36.dp)
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(FeatherIcons.Tool, null, Modifier.size(14.dp), tint = colors.labelTertiary)
            if (thoughts > 0) {
                Text(
                    stringResource(R.string.chat_activity_thoughts, thoughts),
                    style = DsType.small13,
                    color = colors.labelSecondary,
                )
            }
            if (thoughts > 0 && calls.isNotEmpty()) {
                Text("·", style = DsType.small13, color = colors.labelCaption)
            }
            if (calls.isNotEmpty()) {
                Text(
                    stringResource(R.string.chat_tool_group_count, calls.size),
                    style = DsType.small13,
                    color = colors.labelSecondary,
                )
            }
            if (failed > 0) {
                Text(
                    stringResource(R.string.chat_tool_group_failed, failed),
                    style = DsType.caption11,
                    color = colors.error,
                )
            }
            Spacer(Modifier.weight(1f))
            if (running) {
                // The hint that the run is alive. The browser's version narrates the step; this one
                // names the phase, which is the part that answers "is it stuck?".
                Text(
                    stringResource(
                        when {
                            runningCall != null -> R.string.chat_activity_running_tool
                            // A retry is neither thinking nor a tool: it is the wait before the same
                            // call goes out again, and saying so is what keeps a backoff from
                            // reading as a stall.
                            items.last() is RetryNode -> R.string.chat_retrying
                            else -> R.string.chat_thinking
                        },
                    ),
                    style = DsType.caption11,
                    color = colors.accent,
                )
                WorkingDots(color = colors.accent)
            } else {
                Text(
                    elapsed?.let(::formatDurationMs).orEmpty(),
                    style = DsType.caption11,
                    color = colors.labelCaption,
                )
            }
            Icon(
                FeatherIcons.ChevronRight,
                null,
                Modifier.size(14.dp).graphicsLayer { rotationZ = if (expanded) 90f else 0f },
                tint = colors.labelTertiary,
            )
        }
        if (expanded) {
            // Bounded and scrollable inside, as the browser's panel is: opening a long run should not
            // push the answer it belongs to off the screen.
            Column(
                Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                items.forEach { item ->
                    key(item.seq) {
                        when (item) {
                            is ToolCallNode -> ToolCallRow(item, context, compact = true)
                            else -> ChatNodeItem(node = item, context = context)
                        }
                    }
                }
            }
        }
    }
}

/** Three dots that fill in one after another, so a still frame still reads as "alive". */
@Composable
private fun WorkingDots(color: androidx.compose.ui.graphics.Color) {
    val transition = rememberInfiniteTransition(label = "working")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 1200), RepeatMode.Restart),
        label = "workingDots",
    )
    val dots = ".".repeat(phase.toInt().coerceIn(1, 3))
    Text(dots, style = DsType.caption11, color = color, modifier = Modifier.width(14.dp))
}

@Composable
internal fun ContextGroupRow(nodes: List<ChatNode>, context: ChatNodeContext) {
    var expanded by remember(nodes.first().seq) { mutableStateOf(false) }
    val colors = DsTheme.colors
    Column(Modifier.fillMaxWidth().clip(DsShapes.block).background(colors.bgLayer1)
        .border(1.dp, colors.borderL2, DsShapes.block)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(role = Role.Button) { expanded = !expanded }
            .padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(FeatherIcons.Layers, null, Modifier.size(14.dp), tint = colors.labelCaption)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.chat_context_title) + " · " + nodes.size, style = DsType.small13, color = colors.labelTertiary)
            Spacer(Modifier.weight(1f))
            Icon(FeatherIcons.ChevronRight, null, Modifier.size(14.dp).graphicsLayer { rotationZ = if (expanded) 90f else 0f }, tint = colors.labelCaption)
        }
        if (expanded) Column(Modifier.padding(8.dp)) { nodes.forEach { key(it.seq) { ChatNodeItem(it, context) } } }
    }
}

/**
 * The folded steps of one turn.
 *
 * Deliberately the same shape as the two disclosures above — a 36dp header on `bgLayer1` with a
 * chevron — because it is the same gesture at a larger granularity: expand to see what happened.
 */
@Composable
internal fun ProcessRow(row: TranscriptRow.Process, context: ChatNodeContext) {
    var expanded by remember(row.seq) { mutableStateOf(false) }
    val colors = DsTheme.colors
    Column(Modifier.fillMaxWidth().clip(DsShapes.block).background(colors.bgLayer1)
        .border(1.dp, colors.borderL2, DsShapes.block)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(role = Role.Button) { expanded = !expanded }
            .padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(FeatherIcons.Activity, null, Modifier.size(14.dp), tint = colors.labelTertiary)
            Text(
                stringResource(R.string.chat_process_title) + " · " +
                    pluralStringResource(R.plurals.trajectory_step_count, row.steps, row.steps),
                style = DsType.small13,
                color = colors.labelSecondary,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            Icon(FeatherIcons.ChevronRight, null, Modifier.size(14.dp).graphicsLayer { rotationZ = if (expanded) 90f else 0f }, tint = colors.labelTertiary)
        }
        if (expanded) Column(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            row.rows.forEach { step ->
                key(step.seq) {
                    when (step) {
                        is TranscriptRow.Message -> ChatNodeItem(node = step.node, context = context)
                        is TranscriptRow.Activity -> ActivityGroupRow(items = step.items, context = context)
                        is TranscriptRow.Context -> ContextGroupRow(nodes = step.nodes, context = context)
                        is TranscriptRow.Process -> Unit
                    }
                }
            }
        }
    }
}
