package com.hilex.app.ui

import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.asImageBitmap
import com.hilex.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
@Suppress("FunctionName", "TooGenericExceptionCaught") // Local, root and SAF reads surface different I/O failures.
internal fun FilesDirectoryEffects(
    state: FilesScreenState,
    actions: FilesScreenActions,
) {
    with(actions) {
        with(state) {
            // ── Data loading (all file access is containment-enforced by the service; IO off the UI thread) ──
            val query = searchQuery.trim()
            LaunchedEffect(selectedScopeId, currentPath, sortKey, reloadTick, trashOpen, query) {
                if (trashOpen) return@LaunchedEffect
                listingLoading = true
                loadError = null
                listingTruncated = false
                entries = emptyList()
                selected = emptySet()
                val scopeId = selectedScopeId
                val path = currentPath
                val sort = sortKey
                try {
                    if (query.isNotEmpty()) delay(250)
                    val listing =
                        withContext(Dispatchers.IO) {
                            if (query.isEmpty()) {
                                fileManager.listing(scopeId, path, sort)
                            } else {
                                fileManager.searchDirectory(scopeId, path, query, sort) { ensureActive() }
                            }
                        }
                    entries = listing.entries
                    listingTruncated = listing.truncated
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    loadError = failure.message ?: str(R.string.files_read_directory_error)
                }
                listingLoading = false
            }

            FilesTrashEffects(state, actions)
        }
    }
}

@Composable
@Suppress("FunctionName", "TooGenericExceptionCaught") // Backends report different filesystem failures.
private fun FilesTrashEffects(state: FilesScreenState, actions: FilesScreenActions) {
    with(actions) {
        with(state) {
            val trashScope = selectedScopeId
            val pageIndex = trashPageIndex
            LaunchedEffect(trashOpen, trashScope, reloadTick, pageIndex) {
                if (!trashOpen) return@LaunchedEffect
                trashPage = null
                loadError = null
                try {
                    val loaded =
                        withContext(Dispatchers.IO) {
                            fileManager.trashPage(trashScope, pageIndex) { ensureActive() }
                        }
                    if (pageIndex > 0 && !loaded.hasNext &&
                        loaded.entries.isEmpty()
                    ) {
                        trashPageIndex--
                    } else {
                        trashPage = loaded
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    loadError = failure.message ?: str(R.string.files_read_directory_error)
                }
            }
            FilesTrashConfirmationEffect(state, actions)
        }
    }
}

@Composable
@Suppress("FunctionName", "TooGenericExceptionCaught") // Source access can change during confirmation.
private fun FilesTrashConfirmationEffect(state: FilesScreenState, actions: FilesScreenActions) {
    with(actions) {
        with(state) {
            val trashScope = selectedScopeId
            LaunchedEffect(trashOpen, trashScope, preparingTrashDeletion) {
                if (!trashOpen || !preparingTrashDeletion) return@LaunchedEffect
                try {
                    val ids = withContext(Dispatchers.IO) { fileManager.trashSnapshot(trashScope) { ensureActive() } }
                    if (ids.isNotEmpty()) {
                        trashDeletion =
                            TrashDeletion(
                                trashScope,
                                ids,
                                emptyAll = true,
                            )
                    } else {
                        reloadTick++
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    loadError = failure.message ?: str(R.string.files_read_directory_error)
                } finally {
                    preparingTrashDeletion = false
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
internal fun FilesPreviewEffects(
    state: FilesScreenState,
    actions: FilesScreenActions,
) {
    val file = state.openFile
    val scopeId = state.selectedScopeId
    val page = state.viewerPage
    LaunchedEffect(file?.relativePath, scopeId, page) {
        if (file == null || file.isDirectory) return@LaunchedEffect
        state.preview = FilePreviewState.Loading
        val loaded = loadFilePreview(actions, scopeId, file.relativePath, page, state.viewerIdentity)
        // IO completion may resume on a test/effect dispatcher. Publish on Android's UI dispatcher.
        withContext(Dispatchers.Main.immediate) {
            if (state.openFile?.relativePath == file.relativePath && state.selectedScopeId == scopeId &&
                state.viewerPage == page
            ) {
                state.preview = loaded
                if (loaded is FilePreviewState.Ready) {
                    state.viewerIdentity = loaded.info
                    actions.updateLibrary {
                        visited(
                            com.hilex.core.workspace
                                .FileScopePath(scopeId, file.relativePath),
                            false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
internal fun FilesScopeEffects(
    state: FilesScreenState,
    actions: FilesScreenActions,
) {
    with(actions) {
        with(state) {
            LaunchedEffect(fileManager, reloadTick, sourcesOpen, workspacesOpen) {
                try {
                    replaceSources(withContext(Dispatchers.IO) { fileManager.sources() })
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = str(R.string.files_read_directory_error)
                }
            }

            // The conflict dialog's suggested "重命名" target (the next non-colliding sibling).
            LaunchedEffect(conflictTarget) {
                val target = conflictTarget ?: return@LaunchedEffect
                suggestedName =
                    withContext(Dispatchers.IO) { fileManager.nextAvailableName(selectedScopeId, target.second) }
            }

            // HXA-057: when the SAF panel opens, re-verify the live grants (a revoked / dead grant is
            // dropped) — the list never offers a scope the resolver cannot actually resolve.
            LaunchedEffect(safPanelOpen, reloadTick) {
                if (!safPanelOpen) return@LaunchedEffect
                safLoadFailed = false
                try {
                    val live = withContext(Dispatchers.IO) { safTree.liveSources() }
                    // IO may resume on the test/effect dispatcher; publish with other UI results.
                    withContext(Dispatchers.Main.immediate) { safSources = live }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    safSources = emptyList()
                    safLoadFailed = true
                }
            }

            // HXA-058: when the export dialog opens — and each time the destination shape switches to
            // the authorized-tree mode — re-verify the live SAF grants (the export-to-tree destination
            // list never offers a scope the resolver cannot resolve; a WRITE re-verification still
            // happens at export time, fail closed).
            LaunchedEffect(exportOpen, exportMode) {
                if (!exportOpen || exportMode != ExportMode.TREE) return@LaunchedEffect
                exportSources =
                    withContext(Dispatchers.IO) { runCatching { safTree.liveSources() }.getOrDefault(emptyList()) }
            }
        }
    }
}

@Suppress("TooGenericExceptionCaught") // Typed source changes and cancellation are handled before other I/O failures.
private suspend fun loadFilePreview(
    actions: FilesScreenActions,
    scopeId: String,
    relativePath: String,
    page: Long,
    expected: com.hilex.app.files.FileManagerService.FileMeta?,
): FilePreviewState =
    withContext(Dispatchers.IO) {
        try {
            val job = coroutineContext[kotlinx.coroutines.Job]
            val document =
                kotlinx.coroutines.runInterruptible {
                    actions.fileManager.viewerContent(scopeId, relativePath, page, expected) {
                        job?.ensureActive()
                    }
                }
            val image = document.imageBytes?.let { decodeViewerImage(it) }
            FilePreviewState.Ready(
                document.text,
                image,
                document.info,
                document.textPageCount,
                document.imageTooLarge,
                document.imageBytes != null && image == null,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: com.hilex.app.files.ViewerSourceChanged) {
            FilePreviewState.Failed(actions.str(R.string.files_viewer_changed))
        } catch (failure: Exception) {
            android.util.Log.w("HelixFiles", "Preview failed: ${failure.javaClass.simpleName}")
            FilePreviewState.Failed(actions.str(fileFailureMessage(failure, R.string.files_preview_failed)))
        }
    }

/** Decode bounds first, then limit the retained bitmap to at most 2048 × 2048 pixels. */
internal fun decodeViewerImage(
    bytes: ByteArray,
    maxEdge: Int = 2048,
): androidx.compose.ui.graphics.ImageBitmap? {
    require(maxEdge > 0)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while ((bounds.outWidth.toLong() + sample - 1) / sample > maxEdge ||
        (bounds.outHeight.toLong() + sample - 1) / sample > maxEdge
    ) {
        sample *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}
