package com.labteto.dshmobile.data

import com.labteto.dshmobile.core.wire.*
import com.labteto.dshmobile.core.wire.dto.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*

/** One call-keyed card; the host projection, rather than the countdown, decides settlement. */
data class QuestionCardState(
    val sessionId: String,
    val callId: String,
    val questions: List<AskUserQuestionItem>,
    /** Harness 0.4.0 blocking deadline this card observes, or null for a tool-call card. */
    val timeoutId: String? = null,
    val state: String = "open",
    val remainingMs: Long? = null,
    val held: Boolean = false,
    val focused: Boolean = false,
    val hidden: Boolean = false,
    val ready: Boolean = false,
    val queued: Boolean = false,
    val answers: List<AskUserQuestionAnswerItem>? = null,
    val needsAction: Boolean = true,
) { val key: String get() = "$sessionId/$callId" }

/** Session rows combine these kinds with legacy requests without sharing their lifetimes. */
internal fun List<QuestionCardState>.pendingQuestionKinds(): Map<String, Set<String>> =
    filter { it.state == "open" && it.needsAction }.groupBy { it.sessionId }.mapValues { (_, cards) ->
        cards.map { card ->
            if (card.questions.any { it.intent is AskUserQuestionIntent.PlanReview }) "plan-review" else "question"
        }.toSet()
    }

/** Owns live claims across navigation and reconciles late answers against durable projections. */
class QuestionSessions(
    private val scope: CoroutineScope,
    private val api: () -> DshApiClient?,
    private val mux: () -> RemoteStreamMux?,
    private val generation: () -> String?,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val onCapability: (String?, RpcResult<*>) -> Unit = { _, _ -> },
    private val onUnavailable: (String, String, List<AskUserQuestionItem>) -> Unit = { _, _, _ -> },
) {
    private data class Request(val eventId: String, val generation: String, val job: Job?)
    private val lock = Any()
    private val requests = mutableMapOf<String, Request>()
    private var epoch = 0L
    private val versions = mutableMapOf<String, Int>()
    private var revision = 0L
    private val revisions = mutableMapOf<String, Long>()
    private val _cards = MutableStateFlow<List<QuestionCardState>>(emptyList())
    val cards = _cards.asStateFlow()

    fun reset() = synchronized(lock) {
        epoch++
        requests.values.forEach { it.job?.cancel() }; requests.clear(); versions.clear(); revisions.clear(); _cards.value = emptyList()
    }

    fun disconnect() = synchronized(lock) {
        epoch++
        requests.values.forEach { it.job?.cancel() }; requests.clear(); versions.clear(); revisions.clear()
        _cards.value = _cards.value.map { it.copy(ready = false, remainingMs = null) }
    }

    private fun change(key: String, transform: (QuestionCardState) -> QuestionCardState) = synchronized(lock) {
        _cards.value = _cards.value.map { if (it.key == key) transform(it) else it }
    }

    fun removeSession(sessionId: String) = synchronized(lock) {
        val removed = _cards.value.filter { it.sessionId == sessionId }
        removed.forEach { requests.remove(it.key)?.job?.cancel() }
        versions.remove(sessionId)
        revisions.remove(sessionId)
        _cards.value = _cards.value.filterNot { it.sessionId == sessionId }
    }

    fun focus(key: String, focused: Boolean) {
        change(key) { it.copy(focused = focused) }
        // Harness 0.4.0: interacting with a blocking deadline asks the Host to cancel expiry for good.
        if (focused && cards.value.any { it.key == key && !it.held && it.timeoutId != null }) hold(key)
    }
    fun hold(key: String) {
        val card = synchronized(lock) { _cards.value.firstOrNull { it.key == key } } ?: return
        val timeoutId = card.timeoutId
        if (timeoutId == null) {
            change(key) { it.copy(held = true) }
            return
        }
        if (card.held) return
        val client = api() ?: return
        scope.launch {
            when (val result = client.holdQuestionTimeout(card.sessionId, timeoutId)) {
                is RpcResult.Ok -> if (result.value) change(key) {
                    it.copy(held = true, remainingMs = null, ready = true)
                }
                // A failed hold leaves the next gesture free to retry; the Host deadline still stands.
                is RpcResult.Err -> Unit
            }
        }
    }
    fun hide(key: String, hidden: Boolean) = change(key) { it.copy(hidden = hidden) }

    fun requested(sessionId: String, eventId: String, request: AskUserQuestionRequestEvent) {
        val wait = request.wait
        val timeout = request.timeout
        if (wait == null && timeout == null) return
        val clientId = generation() ?: return
        val requestApi = api() ?: return
        val requestMux = mux()
        val callId = wait?.callId ?: "timeout:${timeout!!.id}"
        val key = "$sessionId/$callId"
        fun updateClaim(transform: (QuestionCardState) -> QuestionCardState) = synchronized(lock) {
            val current = requests[key]
            if (current?.eventId == eventId && current.generation == clientId) change(key, transform)
        }
        synchronized(lock) {
            requests.remove(key)?.job?.cancel()
            val old = _cards.value.firstOrNull { it.key == key }
            val card = (old ?: QuestionCardState(sessionId, callId, request.questions, timeoutId = timeout?.id))
                .copy(
                    state = "open",
                    ready = timeout != null || wait?.timed != true,
                    queued = false,
                    answers = null,
                    needsAction = true,
                    timeoutId = timeout?.id ?: old?.timeoutId,
                    remainingMs = if (timeout != null) null else old?.remainingMs,
                    held = if (timeout != null) false else old?.held ?: false,
                )
            _cards.value = _cards.value.filterNot { it.key == key } + card
            val job = when {
                // Harness 0.4.0: a blocking timeout is enforced by the Host. The client observes it
                // through watchTimeout and can only ask the Host to cancel expiry through holdTimeout.
                timeout != null -> scope.launch(start = CoroutineStart.LAZY) {
                    var stream: RemoteStream? = null
                    var countdown: Job? = null
                    var deadline: Long? = null
                    try {
                        val observation = requestMux?.open("userQuestions/watchTimeout", buildJsonObject {
                            put("agentId", sessionId); put("id", timeout.id)
                        }) ?: error("Disconnected")
                        stream = observation
                        while (true) {
                            val item = observation.receive() ?: break
                            val frame = runCatching {
                                WireJson.decodeFromJsonElement(QuestionTimeoutFrame.serializer(), item)
                            }.getOrNull() ?: continue
                            if (frame.held == true) {
                                updateClaim { it.copy(held = true, remainingMs = null, ready = true) }
                                break
                            }
                            val remaining = frame.remainingMs ?: continue
                            deadline = clockMs() + remaining
                            updateClaim { it.copy(remainingMs = remaining, ready = true, held = false) }
                            if (countdown == null) countdown = launch {
                                while (isActive) {
                                    delay(100)
                                    val until = deadline ?: break
                                    val left = (until - clockMs()).coerceAtLeast(0)
                                    updateClaim { if (it.held) it else it.copy(remainingMs = left) }
                                    val current = cards.value.firstOrNull { it.key == key } ?: break
                                    if (current.held || left <= 0) break
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Observing the deadline is an optimisation: the Host still enforces it, and
                        // the card stays answerable without a running countdown.
                    } finally {
                        countdown?.cancel()
                        stream?.cancel()
                    }
                }
                wait != null && wait.timed -> scope.launch(start = CoroutineStart.LAZY) {
                    var stream: RemoteStream? = null
                    try {
                        val claim = requestMux?.open("userQuestions/attachWait", buildJsonObject {
                            put("agentId", sessionId); put("callId", wait.callId)
                        }) ?: error("Disconnected")
                        stream = claim
                        val opening = claim.receive() ?: return@launch
                        val duration = WireJson.decodeFromJsonElement(QuestionWaitFrame.serializer(), opening).remainingMs
                        onCapability(clientId, RpcResult.Ok(Unit))
                        updateClaim { it.copy(remainingMs = duration, ready = true) }
                        coroutineScope {
                            val countdown = launch {
                                var last = clockMs()
                                while (isActive) {
                                    delay(100)
                                    val now = clockMs()
                                    val elapsed = (now - last).coerceAtLeast(0)
                                    last = now
                                    updateClaim { card ->
                                        if (card.held || card.focused || !card.ready) card else
                                            card.copy(remainingMs = card.remainingMs?.let { (it - elapsed).coerceAtLeast(0) })
                                    }
                                    val current = cards.value.firstOrNull { it.key == key } ?: break
                                    if (current.remainingMs == 0L && !current.held && !current.focused) {
                                        requestApi.answerEvent(clientId, eventId, RemoteEventOutcome.Rejected(
                                            error = RemoteEventRejection("UserQuestionError", "The foreground answer window ended", "ASK_TIMED_OUT"),
                                        ))
                                        updateClaim { if (it.state == "open") it.copy(ready = false, remainingMs = null) else it }
                                        // Releasing the claim also lets the host enforce its own deadline
                                        // if the HTTP rejection receipt was lost.
                                        claim.cancel()
                                        break
                                    }
                                }
                            }
                            try { while (claim.receive() != null) { /* claim ends when the host settles */ } }
                            finally { countdown.cancel() }
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        val failure = (e as? RemoteStreamException)?.error?.classifyCapability()
                            ?: RpcError("internal", e.message ?: e.toString())
                        onCapability(clientId, RpcResult.Err(failure))
                        updateClaim { it.copy(ready = false, remainingMs = null) }
                        if (clientId == generation() && failure.code == "capability-unavailable") {
                            updateClaim { it.copy(needsAction = false) }
                            onUnavailable(sessionId, eventId, request.questions)
                        }
                    }
                    finally {
                        stream?.cancel()
                        synchronized(lock) {
                            if (requests[key]?.eventId == eventId) updateClaim {
                                if (it.state == "open") it.copy(ready = false, remainingMs = null) else it
                            }
                        }
                    }
                }
                else -> null
            }
            requests[key] = Request(eventId, clientId, job)
            job?.start()
        }
    }

    fun cancelled(eventId: String) = synchronized(lock) {
        val entry = requests.entries.firstOrNull { it.value.eventId == eventId } ?: return@synchronized
        requests.remove(entry.key)?.job?.cancel()
        // A blocking timeout question never enters the durable projection, so nothing would ever
        // replace its card. A tool-call card stays reachable until its projection settles it.
        if (_cards.value.firstOrNull { it.key == entry.key }?.timeoutId != null) {
            _cards.value = _cards.value.filterNot { it.key == entry.key }
        } else {
            change(entry.key) { it.copy(ready = false, remainingMs = null, needsAction = false) }
        }
    }

    fun projection(sessionId: String, seq: Int, value: JsonElement) {
        val view = runCatching { WireJson.decodeFromJsonElement(UserQuestionsView.serializer(), value) }.getOrNull() ?: return
        synchronized(lock) {
            if (seq < (versions[sessionId] ?: -1)) return
            versions[sessionId] = seq
            revisions[sessionId] = ++revision
            val previous = _cards.value.filter { it.sessionId == sessionId }.associateBy { it.callId }
            val next = view.active.map { question ->
                val old = previous[question.callId]
                val key = "$sessionId/${question.callId}"
                if (question.state == "continued") requests.remove(key)?.job?.cancel()
                (old ?: QuestionCardState(sessionId, question.callId, question.questions)).copy(
                    state = question.state,
                    ready = question.state == "continued" || old?.ready == true,
                    remainingMs = if (question.state == "continued") null else old?.remainingMs,
                )
            }.toMutableList()
            view.settled.forEach { settled ->
                previous[settled.callId]?.let { old ->
                    requests.remove(old.key)?.job?.cancel()
                    next += old.copy(state = "settled", answers = settled.answers, ready = false, queued = false, remainingMs = null, hidden = old.hidden || old.state != "settled")
                }
            }
            // A forwarded request may arrive ahead of the projection that first records it.
            previous.values.filter { it.callId !in next.map(QuestionCardState::callId) && requests.containsKey(it.key) }
                .forEach { next += it }
            _cards.value = _cards.value.filterNot { it.sessionId == sessionId } + next
        }
    }

    fun inbox(sessionId: String, value: JsonElement) {
        val obj = value as? JsonObject ?: return
        val replies = listOf("next-step", "next-turn").flatMap { (obj[it] as? JsonArray).orEmpty() }
            .mapNotNull { row -> (row as? JsonObject)?.get("source") as? JsonObject }
            .filter { it["kind"]?.jsonPrimitive?.contentOrNull == "user-question-reply" }
            .mapNotNull { it["callId"]?.jsonPrimitive?.contentOrNull }.toSet()
        synchronized(lock) {
            revisions[sessionId] = ++revision
            _cards.value = _cards.value.map { if (it.sessionId == sessionId) it.copy(queued = it.state == "continued" && it.callId in replies) else it }
        }
    }

    fun restoreSettled(snapshot: com.labteto.dshmobile.core.session.ConversationSnapshot) {
        val raw = snapshot.projections["userQuestions"] ?: return
        val view = runCatching { WireJson.decodeFromJsonElement(UserQuestionsView.serializer(), raw) }.getOrNull() ?: return
        synchronized(lock) {
            val existing = _cards.value.map { it.key }.toSet()
            val calls = snapshot.nodes.filterIsInstance<com.labteto.dshmobile.core.session.ToolCallNode>().associateBy { it.callId }
            val restored = view.settled.mapNotNull { settled ->
                if ("${snapshot.sessionId}/${settled.callId}" in existing) return@mapNotNull null
                val call = calls[settled.callId] ?: return@mapNotNull null
                val request = runCatching { WireJson.decodeFromString(AskUserQuestionRequestEvent.serializer(), call.arguments) }.getOrNull() ?: return@mapNotNull null
                QuestionCardState(snapshot.sessionId, settled.callId, request.questions, state = "settled", answers = settled.answers, hidden = true)
            }
            _cards.value = _cards.value + restored
        }
    }

    suspend fun answer(key: String, answer: AskUserQuestionAnswer): String? {
        val (answeringEpoch, card, answeringRevision) = synchronized(lock) {
            val card = _cards.value.firstOrNull { it.key == key } ?: return null
            Triple(epoch, card, revisions[card.sessionId])
        }
        val client = api() ?: return "Disconnected"
        if (card.state == "continued") {
            val clientId = generation()
            val result = client.answerContinuedQuestion(card.sessionId, card.callId, answer)
            onCapability(clientId, result)
            return when (result) {
                is RpcResult.Err -> result.error.message
                is RpcResult.Ok -> {
                    synchronized(lock) {
                        if (answeringEpoch == epoch && answeringRevision == revisions[card.sessionId]) {
                            change(key) {
                                if (it.state != "continued") it
                                else if (result.value) it.copy(queued = true, answers = answer.answers)
                                else it.copy(ready = false)
                            }
                        }
                    }
                    null
                }
            }
        }
        val request = synchronized(lock) { requests[key] } ?: return "Disconnected"
        if (request.generation != generation()) return "Disconnected"
        return when (val result = client.answerEvent(request.generation, request.eventId,
            RemoteEventOutcome.Result(value = WireJson.encodeToJsonElement(AskUserQuestionAnswer.serializer(), answer)))) {
            is RpcResult.Err -> result.error.message
            is RpcResult.Ok -> {
                // Sending an event result is not evidence that we won another client's answer.
                synchronized(lock) {
                    if (epoch == answeringEpoch && requests[key] == request) {
                        if (card.timeoutId != null) {
                            // Blocking timeout questions have no projection settlement to remove the
                            // card; our own accepted result ends it.
                            requests.remove(key)?.job?.cancel()
                            _cards.value = _cards.value.filterNot { it.key == key }
                        } else change(key) {
                            if (it.state == "open") it.copy(ready = false, needsAction = false) else it
                        }
                    }
                }
                null
            }
        }
    }
}
