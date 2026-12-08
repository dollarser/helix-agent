package com.hilex.app

import android.app.Application
import com.hilex.app.files.SharedStorageAccess
import com.hilex.runtime.proot.app.ProotSharedVolumeSource
import java.io.File

/** Called in the private runtime process; does not initialize the main-process container. */
abstract class RuntimeStorageApplication :
    Application(),
    ProotSharedVolumeSource {
    override fun sharedVolumes(): List<Pair<File, Boolean>> =
        SharedStorageAccess(this).directories().map { it.path.toFile() to (it.scopeId == SharedStorageAccess.SCOPE_ID) }
}
