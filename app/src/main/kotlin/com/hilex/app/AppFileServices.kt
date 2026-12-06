package com.hilex.app

import android.content.Context
import androidx.core.net.toUri
import com.hilex.app.files.BoundDocumentBackend
import com.hilex.app.files.FileManagerService
import com.hilex.app.files.SafManualFileBackend
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.core.workspace.WorkspaceFileBackend
import com.hilex.feature.files.ContentResolverSafDestinationOpener
import com.hilex.feature.files.ContentResolverSafDestinationReReader
import com.hilex.feature.files.ContentResolverSafDestinationVerifier
import com.hilex.feature.files.ContentResolverSafGrantProbe
import com.hilex.feature.files.ContentResolverSafMetadataReader
import com.hilex.feature.files.ContentResolverSafPermissionRelease
import com.hilex.feature.files.ContentResolverSafSourceOpener
import com.hilex.feature.files.ContentResolverSafTreeCheck
import com.hilex.feature.files.ContentResolverSafTreeDestination
import com.hilex.feature.files.ContentResolverSafTreeLister
import com.hilex.feature.files.ContentResolverSafTreeReader
import com.hilex.feature.files.SafExportPipeline
import com.hilex.feature.files.SafGrantStore
import com.hilex.feature.files.SafImportExportAccess
import com.hilex.feature.files.SafImportPipeline
import com.hilex.feature.files.SafTreeScopeAccess
import com.hilex.feature.files.SafTreeScopeService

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

/** Both the artifact store and manual operations resolve document scopes through this selector. */
internal class AppDocumentBackends(
    private val context: Context,
    private val isBoundDocument: (String) -> Boolean = { false },
    val source: (FileScopePath) -> FileScopePath = { it },
) {
    val grantStore = SafGrantStore(java.io.File(context.filesDir, "workspaces/saf-grants.json").toPath())
    val safTree =
        SafTreeScopeService(
            grantStore,
            ContentResolverSafTreeCheck(context.contentResolver),
            ContentResolverSafPermissionRelease(context.contentResolver)::release,
        )

    fun raw(scope: String) = SafManualFileBackend(context.contentResolver, grantStore, safTree, scope)

    fun select(scope: String): WorkspaceFileBackend? =
        when {
            scope.startsWith(SafGrantStore.SCOPE_ID_PREFIX) -> raw(scope)
            isBoundDocument(scope) -> BoundDocumentBackend(scope, source, ::raw)
            else -> null
        }
}

/** Builds the existing file/SAF adapters against one workspace and one grant store. */
@Suppress("LongParameterList")
internal class AppFileServices(
    private val context: Context,
    workspaceStore: WorkspaceArtifactStore,
    scopeRoots: ScopeRootResolver,
    appScopeId: String,
    strings: (Int, Array<out Any>) -> String,
    checkSharedWriteAccess: (String) -> Unit,
    rootOperations: com.hilex.app.files.RootFileOperations? = null,
    private val documents: AppDocumentBackends = AppDocumentBackends(context),
    workspaceWritable: (String) -> Boolean = { false },
    workspaceSources: () -> List<com.hilex.app.files.FileSource> = { emptyList() },
    workspaceCleanup: ((String) -> Unit)? = null,
) {
    private val safGrantStore = documents.grantStore
    val safTree = documents.safTree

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

    /** Verify a local SAF directory against the platform volume before offering direct access. */
    internal fun verifiedLocalDirectory(source: FileScopePath): String? =
        if (!source.scopeId.startsWith(SafGrantStore.SCOPE_ID_PREFIX)) {
            null
        } else {
            documents.raw(source.scopeId).verifiedLocalDirectory(source.relativePath, sharedStorage) { authority ->
                val info = context.packageManager.resolveContentProvider(authority, 0)
                val flags = info?.applicationInfo?.flags ?: 0
                flags and (
                    android.content.pm.ApplicationInfo.FLAG_SYSTEM or
                        android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                ) != 0
            }
        }

    private val sharedStorage =
        com.hilex.app.files
            .SharedStorageAccess(context.applicationContext)

    val fileManager: FileManagerService =
        FileManagerService(
            workspaceStore,
            scopeRoots,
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
            sharedStorageDirectories = sharedStorage::directories,
            library =
                com.hilex.app.files.FileLibrary(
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
            directoryDocumentUri = { path ->
                val source = documents.source(path)
                if (source.scopeId.startsWith(SafGrantStore.SCOPE_ID_PREFIX)) {
                    documents.raw(source.scopeId).directoryUri(source.relativePath)
                } else {
                    null
                }
            },
            localPathAlternative = { reference ->
                val source = documents.source(FileScopePath.fromModelReference(reference))
                verifiedLocalDirectory(source)
            },
            manual =
                com.hilex.app.files.ManualFileOperations(
                    journal =
                        com.hilex.app.files.ManualTransferJournal(
                            context.noBackupFilesDir.toPath().resolve("manual-transfers"),
                        ),
                    backend = { id ->
                        documents.select(id) ?: when {
                            id == FileManagerService.ROOT_SCOPE_ID -> {
                                rootOperations?.manualBackend() ?: error("Root manual backend not available")
                            }

                            else -> {
                                com.hilex.app.files.NioManualFileBackend(id, scopeRoots, id == appScopeId) {
                                    checkSharedWriteAccess(id)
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

                            com.hilex.app.files.SharedStorageAccess
                                .isScope(id) -> {
                                sharedStorage.isWritable(id)
                            }

                            id.startsWith(SafGrantStore.SCOPE_ID_PREFIX) -> {
                                runCatching {
                                    safTree.resolve(id, com.hilex.feature.files.SafAccessMode.WRITE)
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
                    com.hilex.app.files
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
