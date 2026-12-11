package com.hilex.extensions.mobileuse.tools

import com.hilex.core.policy.AutomationSessionScope
import com.hilex.extensions.mobileuse.MobileWorkflowPaths
import com.hilex.extensions.mobileuse.automation.AndroidPackageName
import com.hilex.extensions.plugin.PluginReviewCall
import com.hilex.extensions.plugin.PluginReviewOffer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

internal fun workflowReviewInstructions(
    scope: AutomationSessionScope?,
    calls: List<PluginReviewCall>,
): PluginReviewOffer? {
    if (scope == null || !Instant.now().isBefore(scope.expiresAt)) return null
    val reads = calls.mapNotNull(::observedDocument)
    return if (reads.isEmpty()) discoveryOffer(scope, calls) else observedOffer(scope, calls, reads)
}

private fun observedOffer(
    scope: AutomationSessionScope,
    calls: List<PluginReviewCall>,
    reads: List<Pair<String, Boolean>>,
): PluginReviewOffer? {
    val path = reviewPath(reads) ?: return null
    val pkg = path.removePrefix(MobileWorkflowPaths.PREFIX).substringBefore('/')
    val authorized = scope.permitsPackage(pkg)
    val attempted =
        calls.filter { it.name in mutations }.mapNotNull { it.argsString("path") }.any {
            it == path || it.substringBeforeLast('/') == path
        }
    val eligible =
        authorized && !attempted && pkg in actionPackages(calls.filter { it.name in DOCUMENT_EVIDENCE_TOOLS })
    return if (eligible) documentOffer(path, reads.last { it.first == path }.second) else null
}

private fun reviewPath(reads: List<Pair<String, Boolean>>): String? {
    val paths = reads.map { it.first }.distinct()
    val samePackage = paths.map { it.substringBefore('/') }.distinct().size == 1
    val documents = paths.filter { '/' in it }
    return if (samePackage) documents.ifEmpty { paths }.singleOrNull() else null
}

private fun documentOffer(
    path: String,
    existing: Boolean,
): PluginReviewOffer {
    val tools = if (existing) setOf("edit", "files_delete") else setOf("write")
    val target =
        if (existing) {
            "Only maintain the document $path. $EDIT_GUIDANCE Delete it only if the whole route is verified obsolete"
        } else if ('/' in path) {
            "Only create the Markdown document $path. $CREATE_GUIDANCE"
        } else {
            "Create one file at $path/<name>.md with write (no overwrite or append). $CREATE_GUIDANCE"
        }
    return PluginReviewOffer(
        "The answer was already delivered. Verify it against this turn's actual observations. " +
            "$target. Available: ${tools.joinToString()}. Save generic verified steps and " +
            "a success check, correct a changed route, or remove a verified obsolete document. Skip equivalent, " +
            "private or uncertain routes. Do not repeat the task. Report effects only from the file receipt.",
        path,
        tools,
    )
}

private const val CREATE_GUIDANCE =
    "Start with YAML frontmatter delimited by --- lines, containing only name (the filename without .md, " +
        "using lowercase letters, digits and single hyphens) and description (when the route applies). " +
        "Follow the closing --- with the verified Markdown steps and success check"

private const val EDIT_GUIDANCE =
    "Use edit to add verified steps or success checks, or correct changed steps. Preserve the rest."

private val mutations = setOf("write", "edit", "files_delete")

private fun discoveryOffer(
    scope: AutomationSessionScope,
    calls: List<PluginReviewCall>,
): PluginReviewOffer? {
    val pkg =
        actionPackages(calls).distinct().singleOrNull()?.takeIf {
            AndroidPackageName.isValid(it) && scope.permitsPackage(it)
        } ?: return null
    val path = MobileWorkflowPaths.PREFIX + pkg
    val conflicting =
        calls.any { call ->
            val ref = call.argsString("path").orEmpty()
            val deniedRootRead = !call.succeeded && call.name == "read" && ref == "${MobileWorkflowPaths.PREFIX}."
            !deniedRootRead && ref.startsWith(MobileWorkflowPaths.PREFIX) &&
                (call.name in mutations || (call.name in setOf("read", "glob") && ref.substringBefore('/') != path))
        }
    return if (conflicting) {
        null
    } else {
        PluginReviewOffer(
            "The answer was already delivered. Skip if there is no reusable, verified route, or read $path. " +
                "If the listing is complete and empty, write one new .md file directly. $CREATE_GUIDANCE. " +
                "Otherwise read a matching listed file. $EDIT_GUIDANCE " +
                "For a distinct route, glob the exact new " +
                "Markdown filename and write only after a complete miss. " +
                "Skip equivalent, private or uncertain routes. Do not repeat the task.",
            path,
            setOf("read"),
        )
    }
}

internal fun PluginReviewCall.argsString(key: String): String? =
    (argsObject()?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun PluginReviewCall.argsObject() = parseReviewObject(arguments)

internal fun parseReviewObject(text: String): JsonObject? =
    try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }
