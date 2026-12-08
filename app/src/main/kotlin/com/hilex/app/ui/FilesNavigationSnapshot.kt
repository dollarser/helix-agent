package com.hilex.app.ui

import androidx.compose.runtime.saveable.listSaver
import com.hilex.app.files.FileManagerService

/** Restore navigation only. Grants, file contents and pending destructive actions are reread. */
internal fun filesNavigationSaver(files: FileManagerService) =
    listSaver<FilesScreenState, Any>(
        save = {
            listOf(
                it.selectedScopeId,
                it.currentPath,
                it.homeOpen,
                it.workspacesOpen,
                it.searchOpen,
                it.searchQuery,
                it.openFile?.relativePath.orEmpty(),
                it.homeEntryPath.orEmpty(),
                it.homeEntryPath != null,
                it.recentOpen,
                it.returnToRecent,
            )
        },
        restore = {
            FilesScreenState(files).apply {
                selectedScopeId = it[0] as String
                currentPath = it[1] as String
                homeOpen = it[2] as Boolean
                workspacesOpen = it[3] as Boolean
                searchOpen = it[4] as Boolean
                searchQuery = it[5] as String
                homeEntryPath = (it[7] as String).takeIf { _ -> it[8] as Boolean }
                recentOpen = it[9] as Boolean
                returnToRecent = it[10] as Boolean
                val previewPath = it[6] as String
                if (previewPath.isNotEmpty()) {
                    openFile =
                        FileManagerService.FileEntry(previewPath.substringAfterLast('/'), previewPath, false, 0, 0)
                }
            }
        },
    )
