package com.helix.app

import android.content.Context
import androidx.core.net.toUri
import com.helix.app.files.FileManagerService
import com.helix.core.workspace.ScopeRootResolver
import com.helix.core.workspace.WorkspaceArtifactStore
import com.helix.feature.files.ContentResolverSafDestinationOpener
import com.helix.feature.files.ContentResolverSafDestinationReReader
import com.helix.feature.files.ContentResolverSafDestinationVerifier
import com.helix.feature.files.ContentResolverSafGrantProbe
import com.helix.feature.files.ContentResolverSafMetadataReader
import com.helix.feature.files.ContentResolverSafPermissionRelease
import com.helix.feature.files.ContentResolverSafSourceOpener
import com.helix.feature.files.ContentResolverSafTreeCheck
import com.helix.feature.files.ContentResolverSafTreeDestination
import com.helix.feature.files.ContentResolverSafTreeLister
import com.helix.feature.files.ContentResolverSafTreeReader
import com.helix.feature.files.SafExportPipeline
import com.helix.feature.files.SafGrantStore
import com.helix.feature.files.SafImportExportAccess
import com.helix.feature.files.SafImportPipeline
import com.helix.feature.files.SafTreeScopeAccess
import com.helix.feature.files.SafTreeScopeService

/**
 * SAF file import/export bundle (HXA-044, platform adapter layer). [SafGrantStore] holds the
 * persisted tree grants whose `content://` URIs never reach the model (doc 10: 模型只看到
 * scopeId); the ContentResolver adapters implement the pipeline seams; the pipelines are
 * fail-closed against a lying provider (doc 07).
 */
@Suppress("LongParameterList") // each adapter is an independently injected pipeline seam
class FeatureFiles(
    val grantStore: SafGrantStore,
    val metadataReader: ContentResolverSafMetadataReader,
    val sourceOpener: ContentResolverSafSourceOpener,
    val importPipeline: SafImportPipeline,
    val exportPipeline: SafExportPipeline,
    val destinationOpener: ContentResolverSafDestinationOpener,
    val destinationVerifier: ContentResolverSafDestinationVerifier,
    val grantProbe: ContentResolverSafGrantProbe,
    // HXA-058: the file-manager transfer seams (folder enumeration, tree-destination creation,
    // post-export re-read). Same ContentResolver, same fail-closed adapter layer.
    val treeLister: ContentResolverSafTreeLister,
    val treeDestination: ContentResolverSafTreeDestination,
    val destinationReReader: ContentResolverSafDestinationReReader,
    val persistTreePermission: (String, Int) -> Unit,
)

/** Builds the existing file/SAF adapters against one workspace and one grant store. */
@Suppress("LongParameterList")
internal class AppFileServices(
    private val context: Context,
    scopeRoots: ScopeRootResolver,
    appScopeId: String,
    strings: (Int, Array<out Any>) -> String,
    rootOperations: com.helix.app.files.RootFileOperations? = null,
    documentBackend: (String) -> com.helix.core.workspace.WorkspaceFileBackend? = { null },
    metadataRoot: (String) -> java.nio.file.Path? = { null },
    workspaceWritable: (String) -> Boolean = { false },
    sourceReference: (com.helix.core.workspace.FileScopePath) -> com.helix.core.workspace.FileScopePath = { it },
    externalScope: (String) -> Boolean = { false },
    workspaceSources: () -> List<com.helix.app.files.FileSource> = { emptyList() },
    workspaceCleanup: ((String) -> Unit)? = null,
) {
    private val safGrantStore: SafGrantStore =
        SafGrantStore(java.io.File(context.filesDir, "workspaces/saf-grants.json").toPath())

    /**
     * The SAF tree scope service (HXA-057: persisted SAF tree scope 接线). Re-verifies every grant
     * in real time (grant / provider identity / root document / read-write mode) and fails closed on
     * revocation, provider-gone, restart, read-only grant or URI change. The file manager reuses
     * the same live grant service for reads and manual writes. Tools see only opaque scope IDs.
     */
    val safTree: SafTreeScopeService =
        SafTreeScopeService(
            safGrantStore,
            ContentResolverSafTreeCheck(context.contentResolver),
            ContentResolverSafPermissionRelease(context.contentResolver)::release,
        )

    /**
     * The SAF tree scope access the file manager consumes (HXA-057): the scope service + the
     * read-only browse backend and share directory. Manual SAF writes are separately composed
     * below and never reuse an Agent Tool scope.
     */
    private val safAccess: SafTreeScopeAccess =
        SafTreeScopeAccess(
            service = safTree,
            reader = ContentResolverSafTreeReader(context.contentResolver, safGrantStore),
            shareDir = java.io.File(context.filesDir, "workspaces/saf-share").toPath(),
        )

    /**
     * SAF adapter bundle (HXA-044 + HXA-058; PRD: SAF scope 默认复制到应用私有目录处理). Reuses the
     * shared [safGrantStore] (HXA-057); the import pipeline targets the app workspace `input/`
     * region through the same [scopeRoots] the file tools use, and the export pipeline reads from
     * that scope's user regions. The HXA-058 seams add folder enumeration (picker one-shot grant),
     * tree-destination creation (persisted authorized tree) and the post-export re-read.
     */
    val featureFiles: FeatureFiles =
        run {
            val resolver = context.contentResolver
            val sourceOpener = ContentResolverSafSourceOpener(resolver)
            val destinationOpener = ContentResolverSafDestinationOpener(resolver)
            val destinationVerifier = ContentResolverSafDestinationVerifier(resolver)
            FeatureFiles(
                grantStore = safGrantStore,
                metadataReader = ContentResolverSafMetadataReader(resolver),
                sourceOpener = sourceOpener,
                importPipeline = SafImportPipeline(scopeRoots, sourceOpener),
                exportPipeline = SafExportPipeline(scopeRoots, destinationOpener, destinationVerifier),
                destinationOpener = destinationOpener,
                destinationVerifier = destinationVerifier,
                grantProbe = ContentResolverSafGrantProbe(resolver),
                treeLister = ContentResolverSafTreeLister(resolver),
                treeDestination = ContentResolverSafTreeDestination(resolver, safGrantStore),
                destinationReReader = ContentResolverSafDestinationReReader(resolver),
                persistTreePermission = { reference, flags ->
                    val read = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    val write = android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    require(flags and read != 0) { "Tree read permission was not granted" }
                    require(flags and android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0) {
                        "Tree permission is not persistable"
                    }
                    resolver.takePersistableUriPermission(reference.toUri(), flags and (read or write))
                },
            )
        }

    /**
     * The file-manager facade (HXA-046 + HXA-057 + HXA-058): delegates ordinary scopes to the tool pipeline's
     * containment-enforced [scopeRoots]. A separately resolved shared-storage root belongs only to
     * explicit user browsing and never becomes an Agent scope. [appScopeId]
     * is the always-present workspace. Explicit manual shared-storage and writable SAF operations
     * are separate from developer Agent all-files roots and recheck their own permissions.
     * HXA-058 adds the 导入/导出 entries: the HXA-044 pipelines driven by the file manager's
     * explicit user actions (pickers / authorized trees) — no chat message, no Provider call, no
     * Agent scope expansion.
     */
    internal fun verifiedLocalDirectory(source: com.helix.core.workspace.FileScopePath): String? =
        if (!source.scopeId.startsWith("saf-")) {
            null
        } else {
            com.helix.app.files
                .SafManualFileBackend(
                    context.contentResolver,
                    safGrantStore,
                    safTree,
                    source.scopeId,
                ).verifiedLocalDirectory(source.relativePath, sharedStorage) { authority ->
                    val info = context.packageManager.resolveContentProvider(authority, 0)
                    val flags = info?.applicationInfo?.flags ?: 0
                    flags and (
                        android.content.pm.ApplicationInfo.FLAG_SYSTEM or
                            android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                    ) != 0
                }
        }

    private val sharedStorage =
        com.helix.app.files
            .SharedStorageAccess(context.applicationContext)

    // The manual root is deliberately absent from scopeRoots used by tools and exports.
    private val manualRoots =
        ScopeRootResolver { id ->
            if (com.helix.app.files.SharedStorageAccess
                    .isScope(id)
            ) {
                sharedStorage.resolveRoot(id)
            } else {
                scopeRoots.resolveRoot(id)
            }
        }

    val fileManager: FileManagerService =
        FileManagerService(
            WorkspaceArtifactStore(
                manualRoots,
                documentBackend = documentBackend,
                metadataRoot = metadataRoot,
                externalScope = externalScope,
            ),
            manualRoots,
            appScopeId,
            safAccess,
            SafImportExportAccess(
                importPipeline = featureFiles.importPipeline,
                exportPipeline = featureFiles.exportPipeline,
                sourceMetadata = featureFiles.metadataReader,
                treeLister = featureFiles.treeLister,
                treeDestination = featureFiles.treeDestination,
                destinationReReader = featureFiles.destinationReReader,
            ),
            // HXA-069: the facade's user-visible status/detail texts are stable string-resource
            // ids, localized against the CHOSEN app language at emit time (via the injected locale resolver).
            strings = { id, args -> strings(id, args) },
            shareCacheRoot = java.io.File(context.cacheDir, "device-share"),
            sharedStorageGranted = sharedStorage::isGranted,
            sharedStorageDirectories = sharedStorage::directories,
            library =
                com.helix.app.files.FileLibrary(
                    read = {
                        context
                            .getSharedPreferences(
                                "file-library",
                                android.content.Context.MODE_PRIVATE,
                            ).getString("v1", null)
                    },
                    write = { value ->
                        persistFileLibrary(context, value)
                    },
                ),
            localPathAlternative = { reference ->
                val source =
                    sourceReference(
                        com.helix.core.workspace.FileScopePath
                            .fromModelReference(reference),
                    )
                verifiedLocalDirectory(source)
            },
            manual =
                com.helix.app.files.ManualFileOperations(
                    journal =
                        com.helix.app.files.ManualTransferJournal(
                            context.noBackupFilesDir.toPath().resolve("manual-transfers"),
                        ),
                    backend = { id ->
                        documentBackend(id) ?: when {
                            id.startsWith(SafGrantStore.SCOPE_ID_PREFIX) -> {
                                com.helix.app.files
                                    .SafManualFileBackend(context.contentResolver, safGrantStore, safTree, id)
                            }

                            id == FileManagerService.ROOT_SCOPE_ID -> {
                                rootOperations?.manualBackend() ?: error("Root manual backend not available")
                            }

                            else -> {
                                com.helix.app.files.NioManualFileBackend(id, manualRoots, id == appScopeId) {
                                    if (com.helix.app.files.SharedStorageAccess
                                            .isScope(id)
                                    ) {
                                        check(sharedStorage.isWritable()) {
                                            "Shared storage write permission is required"
                                        }
                                    }
                                }
                            }
                        }
                    },
                    writable = { id ->
                        when {
                            id.startsWith("ws-") -> {
                                workspaceWritable(id)
                            }

                            id == appScopeId -> {
                                true
                            }

                            com.helix.app.files.SharedStorageAccess
                                .isScope(id) -> {
                                sharedStorage.isWritable()
                            }

                            id.startsWith(SafGrantStore.SCOPE_ID_PREFIX) -> {
                                runCatching {
                                    safTree.resolve(id, com.helix.feature.files.SafAccessMode.WRITE)
                                }.isSuccess
                            }

                            id == FileManagerService.ROOT_SCOPE_ID -> {
                                rootOperations?.isRootGranted() == true
                            }

                            else -> {
                                false
                            }
                        }
                    },
                ),
            rootOperations = rootOperations,
            workspaceSources = workspaceSources,
            workspaceCleanup = workspaceCleanup,
        ).also { manager ->
            manager.directorySync =
                lazy {
                    com.helix.app.files
                        .directorySyncService(context, requireNotNull(manager.manual))
                }
        }
}

// KTX edit returns Unit; persistence must still report a failed commit to the caller.
@android.annotation.SuppressLint("UseKtx")
private fun persistFileLibrary(
    context: Context,
    value: String,
) {
    check(
        context
            .getSharedPreferences("file-library", Context.MODE_PRIVATE)
            .edit()
            .putString("v1", value)
            .commit(),
    ) {
        "File library could not be saved"
    }
}
