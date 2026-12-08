package com.hilex.runtime.proot.app

import java.io.File

/** BusyBox reads /proc/mounts. Describe the filesystems reachable through this PTY's PRoot mappings. */
internal object TerminalMountTable {
    fun binding(
        root: File,
        bindArguments: List<String>,
        temporary: File,
    ): List<String> {
        val mappings =
            listOf(root.path to "/") +
                bindArguments.chunked(2).map { (flag, binding) ->
                    require(flag == "-b")
                    File(binding.substringBefore(':')).canonicalPath to binding.substringAfter(':', binding)
                }
        val table = File(temporary, "guest-mounts")
        table.writeText(project(File("/proc/self/mounts").readLines(), mappings))
        // Bind the guest name itself: resolving the procfs symlink would target a process-specific path.
        return listOf("-b", "${table.path}:/proc/mounts!")
    }

    internal fun project(
        hostRows: List<String>,
        mappings: List<Pair<String, String>>,
    ): String {
        val mounts = hostRows.map { row -> row.split(' ').also { require(it.size == 6) } }
        val visible = linkedMapOf<String, List<String>>()
        for ((source, target) in mappings) {
            val path = escape(source)
            val containing =
                mounts.lastOrNull { it[1] == path } ?: mounts
                    .filter {
                        path.startsWith(it[1].trimEnd('/') + "/")
                    }.maxBy { it[1].length }
            visible[escape(target)] = containing
            for (mount in mounts) {
                if (mount[1].startsWith("$path/")) {
                    visible[escape(target.trimEnd('/')) + mount[1].removePrefix(path)] = mount
                }
            }
        }
        return visible.entries.joinToString("\n", postfix = "\n") { (path, row) ->
            (listOf(row.first(), path) + row.drop(2)).joinToString(" ")
        }
    }

    private fun escape(path: String): String =
        path
            .replace("\\", "\\134")
            .replace(" ", "\\040")
            .replace("\t", "\\011")
            .replace("\n", "\\012")
}
