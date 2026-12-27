package com.labteto.dshmobile.core.session

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The header stays at the original project while a session can enter a worktree. */
fun effectiveWorkingDirectory(projections: Map<String, JsonElement>?, original: String?): String? =
    (projections?.get("workingDirectory") as? JsonPrimitive)
        ?.takeIf { it.isString && it.content.isNotBlank() }?.content ?: original

/**
 * The absolute root directory a Session's file requests address, and the execution host that owns it.
 * Harness 0.4.0's `workingDirectoryHost` projection is null for local work and carries `{id, cwd}` for a
 * remote execution host; an absent projection is the local case. A Session with no directory has no root.
 */
data class WorkspaceRoot(val path: String, val hostId: String? = null)

fun workspaceRootOf(projections: Map<String, JsonElement>?, original: String?): WorkspaceRoot? {
    val host = projections?.get("workingDirectoryHost") as? JsonObject
    val hostId = (host?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    val hostCwd = (host?.get("cwd") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    if (hostId != null && hostCwd != null) return WorkspaceRoot(hostCwd, hostId)
    val directory = effectiveWorkingDirectory(projections, original)?.takeIf { it.isNotBlank() } ?: return null
    return WorkspaceRoot(directory)
}
