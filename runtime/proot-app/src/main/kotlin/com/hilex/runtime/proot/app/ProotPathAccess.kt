package com.hilex.runtime.proot.app

import android.content.Context
import java.io.File

/** Implemented by the installed host Application, never by an IPC caller. */
interface ProotSharedVolumeSource {
    /** Current Android-authorized mounted roots; only the primary has a /sdcard alias. */
    fun sharedVolumes(): List<Pair<File, Boolean>>
}

/** Runtime-side OS boundary; selected scopes and user authorization remain independently checked in the host. */
internal object ProotPathAccess {
    fun verify(
        context: Context,
        directory: File,
    ) {
        val privateRoots = listOf("app", "managed").map { File(context.filesDir.canonicalFile, "workspaces/$it") }
        val external = context.getExternalFilesDirs(null).filterNotNull().map { it.canonicalFile }
        val shared = shellVolumes(context).map { it.first.canonicalFile }
        require(
            (privateRoots + external + shared).any { root ->
                root.path == root.canonicalPath && directory.toPath().startsWith(root.toPath())
            },
        ) { "Workspace has no authorized direct filesystem mapping" }
        require(directory.path == directory.canonicalPath && directory.isDirectory)
        // A path string and canRead() alone do not prove this process can enumerate the directory.
        java.nio.file.Files
            .newDirectoryStream(directory.toPath())
            .use { it.iterator().hasNext() }
    }

    /** Built only for a fresh shell, never on attach/query/collection. No host path comes from IPC. */
    fun shellBindings(context: Context): List<String> = volumeBindings(shellVolumes(context))

    private fun shellVolumes(context: Context): List<Pair<File, Boolean>> =
        (context.applicationContext as? ProotSharedVolumeSource)?.sharedVolumes().orEmpty()

    // Guest destination only. The host path always comes from Android's current volume inventory.
    @android.annotation.SuppressLint("SdCardPath")
    private const val PRIMARY_GUEST_ALIAS = "/sdcard"

    internal fun volumeBindings(volumes: List<Pair<File, Boolean>>): List<String> {
        val targets = linkedMapOf<String, File>()
        for ((root, primary) in volumes) {
            require(root.isAbsolute && root.parentFile != null && root.path == root.canonicalPath)
            require(root.path.none { it == ':' || it == '!' || it.isISOControl() })
            val names = if (primary) listOf(root.path, PRIMARY_GUEST_ALIAS).distinct() else listOf(root.path)
            for (target in names) {
                require(target != PRIMARY_GUEST_ALIAS || primary)
                require(targets.put(target, root) == null) { "Ambiguous shared volume mapping" }
            }
        }
        return targets.flatMap { (target, root) -> listOf("-b", "${root.path}:$target") }
    }
}
