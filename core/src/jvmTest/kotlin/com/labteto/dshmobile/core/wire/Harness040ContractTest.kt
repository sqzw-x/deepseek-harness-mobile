package com.labteto.dshmobile.core.wire

import com.labteto.dshmobile.core.DshCore
import com.labteto.dshmobile.core.session.WorkspaceRoot
import com.labteto.dshmobile.core.session.workspaceRootOf
import com.labteto.dshmobile.core.wire.dto.*
import kotlinx.io.Source
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** The 0.4.0 shapes the client consumes even when it sends no request: environments, search frames and question deadlines. */
class Harness040ContractTest {
    private class Transport : RpcTransport {
        override suspend fun post(path: String, body: String): RpcHttpResponse = error("unused")
        override suspend fun <T> download(path: String, consume: (String?, String?, Source) -> T): T = error("unused")
        override suspend fun upload(path: String, contentType: String, contentLength: Long, body: Source, onProgress: ((Long) -> Unit)?): RpcHttpResponse = error("unused")
    }

    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun `the protocol baseline names harness 0_4_0_rc_1`() {
        assertEquals("0.4.0-rc.1", DshCore.PROTOCOL_BASELINE)
    }

    @Test fun `workspace locations carry a path and only a non-local host`() {
        val local = WireJson.encodeToJsonElement(WorkspaceLocation.serializer(), WorkspaceLocation("/work/a.kt")).jsonObject
        assertEquals(setOf("path"), local.keys)
        val remote = WireJson.encodeToJsonElement(WorkspaceLocation.serializer(), WorkspaceLocation("/srv/a.kt", "build")).jsonObject
        assertEquals("/srv/a.kt", remote["path"]?.jsonPrimitive?.content)
        assertEquals("build", remote["hostId"]?.jsonPrimitive?.content)
    }

    @Test fun `workspace baseline carries default environments and environment frames decode`() {
        val baseline = WireJson.decodeFromJsonElement(
            WorkspaceFollowFrameSerializer,
            obj(
                """{"type":"baseline","value":{"items":[{"workspaceId":"w","defaultEnvironmentId":"env","path":"/work","title":"Work","sessionIds":["s"],"createdAt":"2026-01-01T00:00:00.000Z","updatedAt":"2026-01-01T00:00:00.000Z"}],"environments":[{"environmentId":"env","resources":[{"kind":"dir","path":"/work"}],"createdAt":"2026-01-01T00:00:00.000Z","updatedAt":"2026-01-01T00:00:00.000Z"}],"archivedSessionIds":[],"pinnedSessionIds":[]}}""",
            ),
        ) as WorkspaceFollowFrame.Baseline
        assertEquals("env", baseline.workspaces.single().defaultEnvironmentId)
        assertEquals(EnvironmentView("env", listOf(EnvironmentResource("dir", "/work")), "2026-01-01T00:00:00.000Z", "2026-01-01T00:00:00.000Z"), baseline.environments.single())

        val changed = WireJson.decodeFromJsonElement(
            WorkspaceFollowFrameSerializer,
            obj("""{"type":"environment","environment":{"environmentId":"env2","resources":[{"kind":"dir","path":"/next"}]}}"""),
        ) as WorkspaceFollowFrame.Environment
        assertEquals("env2", changed.environment.environmentId)
        assertEquals("/next", changed.environment.resources.single().path)

        val removed = WireJson.decodeFromJsonElement(
            WorkspaceFollowFrameSerializer,
            obj("""{"type":"environmentRemoved","environmentId":"env"}"""),
        ) as WorkspaceFollowFrame.EnvironmentRemoved
        assertEquals("env", removed.environmentId)
    }

    @Test fun `search stream request and frames match the 0_4_0 names`() {
        val api = DshApiClient(Transport())
        val args = api.sessionSearchStreamArgs("needle")
        assertEquals(setOf("request"), args.keys)
        val request = args.getValue("request").jsonObject
        assertEquals("needle", request["query"]?.jsonPrimitive?.content)
        assertEquals("include", request["archived"]?.jsonPrimitive?.content)
        assertNull(api.sessionSearchStreamArgs("needle", archived = null).getValue("request").jsonObject["archived"])

        val matches = WireJson.decodeFromJsonElement(
            SessionSearchFrame.serializer(),
            obj("""{"type":"matches","items":[{"sessionId":"s","title":"Title","field":"prompt","snippet":"a needle here","highlights":[{"start":2,"end":8}]}]}"""),
        )
        assertEquals("matches", matches.type)
        val hit = matches.items.single()
        assertEquals("Title", hit.title)
        assertEquals("prompt", hit.field)
        assertEquals("a needle here", hit.snippet)
        assertEquals(1, hit.highlights.size)

        val done = WireJson.decodeFromJsonElement(
            SessionSearchFrame.serializer(),
            obj("""{"type":"done","hasMore":false,"available":false,"complete":false,"progress":{"state":"degraded"}}"""),
        )
        assertEquals("done", done.type)
        assertFalse(done.available)
        assertFalse(done.complete)
        assertEquals("degraded", done.progress?.get("state")?.jsonPrimitive?.content)
    }

    @Test fun `queue resume and blocking question timeouts use their request names`() {
        val resume = WireJson.encodeToJsonElement(SessionResumeQueueRequest.serializer(), SessionResumeQueueRequest("s")).jsonObject
        assertEquals(setOf("sessionId"), resume.keys)
        assertEquals("s", resume["sessionId"]?.jsonPrimitive?.content)
        val accepted = WireJson.decodeFromJsonElement(SessionResumeQueueValue.serializer(), obj("""{"accepted":true}"""))
        assertTrue(accepted.accepted)

        val request = WireJson.decodeFromJsonElement(
            AskUserQuestionRequestEvent.serializer(),
            obj("""{"questions":[],"timeout":{"id":"deadline"}}"""),
        )
        assertNull(request.wait)
        assertEquals("deadline", request.timeout?.id)
        val waiting = WireJson.decodeFromJsonElement(
            AskUserQuestionRequestEvent.serializer(),
            obj("""{"questions":[],"wait":{"callId":"call","timed":true}}"""),
        )
        assertNull(waiting.timeout)
        assertEquals("call", waiting.wait?.callId)

        val remaining = WireJson.decodeFromJsonElement(QuestionTimeoutFrame.serializer(), obj("""{"remainingMs":1200}"""))
        assertEquals(1200L, remaining.remainingMs)
        assertNull(remaining.held)
        val held = WireJson.decodeFromJsonElement(QuestionTimeoutFrame.serializer(), obj("""{"held":true}"""))
        assertEquals(true, held.held)
        assertNull(held.remainingMs)
    }

    @Test fun `a workspace root prefers the execution host and falls back to the effective directory`() {
        val hosted = mapOf<String, JsonElement>(
            "workingDirectory" to JsonPrimitive("/local/tree"),
            "workingDirectoryHost" to obj("""{"id":"build","cwd":"/srv/tree"}"""),
        )
        assertEquals(WorkspaceRoot("/srv/tree", "build"), workspaceRootOf(hosted, "/original"))
        assertEquals(
            WorkspaceRoot("/local/tree"),
            workspaceRootOf(mapOf("workingDirectory" to JsonPrimitive("/local/tree")), "/original"),
        )
        assertEquals(WorkspaceRoot("/original"), workspaceRootOf(null, "/original"))
        assertNull(workspaceRootOf(mapOf("workingDirectoryHost" to JsonNull), null))
    }
}
