package com.helix.app.files

import com.helix.core.storage.HelixStorage
import com.helix.core.workspace.FileScopePath

/** IO-only projection. Eligibility is advisory; cleanup rechecks references under admission. */
internal fun workspaceFileSources(
    storage: HelixStorage,
    writable: (String) -> Boolean,
): List<FileSource> =
    storage.workspaces.list().filter { it.availability != "DELETED" }.map { resource ->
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
                ?: resource.id,
            FileSourceKind.WORKSPACE,
            supportsMutation = resource.availability == "READY" && writable(resource.id),
            workspaceBackend = resource.backend,
            available = resource.availability == "READY",
            ownerSessionId = resource.ownerSessionId.takeIf { resource.ownership == "MANAGED" },
            registeredRoot =
                resource.takeIf { it.ownership == "EXTERNAL" }?.let {
                    FileScopePath.fromModelReference(
                        it.locator,
                    )
                },
            cleanupEligible =
                resource.ownership == "MANAGED" &&
                    resource.availability in
                    setOf("READY", "CLEANUP_FENCED", "CLEANUP_QUARANTINED", "CLEANUP_PURGING") &&
                    !storage.workspaces.retentionReferences(resource.id).retained,
        )
    }
