package com.labteto.dshmobile.ui.screens.main

import com.labteto.dshmobile.core.session.WorkspaceRoot
import com.labteto.dshmobile.core.wire.dto.WorkspaceLocation

/**
 * Path helpers for the Files and Preview panels.
 *
 * `workspaceFiles/list` answers `path` as the directory path RELATIVE to the most specific
 * authorized root, and the EMPTY STRING for the root itself. Harness 0.4.0 requires every other
 * call to name an absolute `WorkspaceLocation`, so the panel keeps one canonical shape to join
 * entry names onto (`.` for the root, no leading `/` on a relative path) and converts it against
 * the Session's root only at the request boundary. The bug these helpers defend against: joining
 * the raw root listing (`""`) produced `/name`, which the host answered with
 * `workspace-file/not-found: no entry at "/name"`.
 */

/** Segments of a host path: `/`-separated on the wire even when a reference arrives with `\`. */
private fun pathSegments(value: String): List<String> =
    value.trim().replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }

/**
 * Canonical form of one host path for a request, a join, or display: `\` folded to `/`, no empty
 * or `.` segments, no trailing separator, `.` for the workspace root. An absolute path keeps its
 * root (`/x`, `G:/x`, and the `//server/share` a Windows workspace on a network share uses); a
 * workspace-relative path never gets one.
 */
internal fun workspacePath(value: String?): String {
    val raw = value.orEmpty().trim().replace('\\', '/')
    val joined = pathSegments(raw).joinToString("/")
    return when {
        joined.isEmpty() -> when {
            // The `//` of a UNC path is a root marker, not an empty segment to collapse to "/".
            raw.startsWith("//") -> "//"
            raw.startsWith('/') -> "/"
            else -> "."
        }
        raw.startsWith("//") -> "//$joined"
        raw.startsWith('/') -> "/$joined"
        else -> joined
    }
}

/**
 * The workspace path of the entry called [name] inside [directory].
 *
 * A root listing (`directory` empty, `"."`, or the host's `""`) joins as `name`; any other
 * directory joins workspace-relative, so the result never starts with `/` and never contains `//`
 * or a `./` artifact. An absolute directory keeps its shape (`G:/work` + `README.md`).
 */
internal fun workspaceChildPath(directory: String?, name: String): String {
    val base = workspacePath(directory)
    val entry = pathSegments(name).joinToString("/")
    return when {
        entry.isEmpty() -> base
        base == "." -> entry
        base == "/" -> "/$entry"
        base == "//" -> "//$entry"
        else -> "$base/$entry"
    }
}

/**
 * The parent directory shown by the Files "up" action, or `.` when there is none.
 *
 * The root has no parent, so it stays `.`: an empty result would make the panel request an empty
 * `path`, which `workspaceFiles/list` refuses with `gateway/bad-request`.
 */
internal fun workspaceParentPath(directory: String?): String {
    val path = workspacePath(directory)
    if (path == "." || path == "/" || path == "//") return "."
    val cut = path.substringBeforeLast('/', "")
    return when {
        cut.isNotEmpty() -> cut
        // A path whose own entry is directly under an absolute root ("/x", "G:").
        path.startsWith('/') -> "/"
        else -> "."
    }
}

private fun isAbsoluteWorkspacePath(path: String): Boolean =
    path.startsWith('/') || (path.length >= 2 && path[0].isLetter() && path[1] == ':')

private fun absoluteRoot(root: String): String =
    if (root.length == 2 && root[0].isLetter() && root[1] == ':') "$root/" else root

/**
 * One panel path resolved against [root] into the absolute path harness 0.4.0 requires. `.` is the
 * root itself, an already-absolute path is kept as it is, and a relative path joins onto the root
 * with its separator style. Null when the Session has no absolute root to resolve against.
 */
internal fun workspaceAbsolutePath(root: String?, path: String?): String? {
    val base = root?.takeIf { it.isNotBlank() }?.let { absoluteRoot(workspacePath(it)) } ?: return null
    if (base == "." || !isAbsoluteWorkspacePath(base)) return null
    val target = workspacePath(path)
    return when {
        target == "." -> base
        isAbsoluteWorkspacePath(target) -> target
        else -> workspaceChildPath(base, target)
    }
}

/** Build the `WorkspaceLocation` argument for a panel path, carrying the Session's execution host. */
internal fun workspaceLocation(root: WorkspaceRoot?, path: String?): WorkspaceLocation? {
    val base = root ?: return null
    val absolute = workspaceAbsolutePath(base.path, path) ?: return null
    return WorkspaceLocation(path = absolute, hostId = base.hostId)
}
