package com.hilex.runtime.proot.app

import java.io.File

/** Android 10+ platform paths shared by local jobs and interactive terminals. */
internal object AndroidSystemBindings {
    private val required = listOf("/system", "/apex")
    private val optional = listOf("/vendor", "/product", "/system_ext", "/odm", "/linkerconfig/ld.config.txt")

    fun arguments(accessible: (String) -> Boolean = ::accessiblePath): List<String> {
        required.forEach { check(accessible(it)) { "Required Android system directory unavailable: $it" } }
        return (required + optional.filter(accessible)).flatMap { listOf("-b", it) }
    }

    private fun accessiblePath(path: String): Boolean = File(path).run { if (isDirectory) canExecute() else canRead() }
}
