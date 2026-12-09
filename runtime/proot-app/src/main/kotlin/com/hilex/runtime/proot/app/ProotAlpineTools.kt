package com.hilex.runtime.proot.app

/** Bind APK-installed Alpine programs and their runtime data without modifying the shared rootfs. */
internal object ProotAlpineTools {
    private val guestPaths =
        mapOf(
            "file" to "/usr/bin/file",
            "jq" to "/usr/bin/jq",
            "magic" to "/usr/lib/libmagic.so.1",
            "jqlib" to "/usr/lib/libjq.so.1",
            "onig" to "/usr/lib/libonig.so.5",
            "mgc" to "/usr/share/misc/magic.mgc",
        )

    fun bindings(nativeLibraryDir: String): List<String> =
        guestPaths.flatMap { (name, path) -> listOf("-b", "$nativeLibraryDir/libhilex_alpine_$name.so:$path") }
}
