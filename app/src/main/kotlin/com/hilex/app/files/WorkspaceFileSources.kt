package com.hilex.app.files

import com.hilex.core.storage.HelixStorage
import com.hilex.core.workspace.FileScopePath

/** IO-only projection. Eligibility is advisory; cleanup rechecks references under admission. */
internal fun workspaceFileSources(
    storage: HelixStorage,
    fallbackName: String,
    writable: (String) -> Boolean,
): List<FileSource> =
    storage.workspaces.list().filter { it.availability != "DELETED" }.map { resource ->
        val root = resource.takeIf { it.ownership == "EXTERNAL" }?.let { FileScopePath.fromModelReference(it.locator) }
        FileSource(
            resource.id,
            storage.projects
                .forWorkspace(resource.id)
                .firstOrNull()
                ?.name
                ?: resource.ownerSessionId?.let {
                    storage.sessions
                        .find(it)
                        ?.title
                        ?.takeIf(String::isNotBlank)
                }
                ?: root?.relativePath?.takeIf(String::isNotBlank)
                ?: fallbackName,
            FileSourceKind.WORKSPACE,
            supportsMutation = resource.availability == "READY" && writable(resource.id),
            workspaceBackend = resource.backend,
            available = resource.availability == "READY",
            ownerSessionId = resource.ownerSessionId.takeIf { resource.ownership == "MANAGED" },
            registeredRoot = root,
            cleanupEligible =
                resource.ownership == "MANAGED" &&
                    resource.availability in
                    setOf("READY", "CLEANUP_FENCED", "CLEANUP_QUARANTINED", "CLEANUP_PURGING") &&
                    !storage.workspaces.retentionReferences(resource.id).retained,
        )
    }
