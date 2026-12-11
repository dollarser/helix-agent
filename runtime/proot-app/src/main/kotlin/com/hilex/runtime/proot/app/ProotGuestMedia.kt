package com.hilex.runtime.proot.app

import android.content.Context
import com.hilex.runtime.proot.core.GuestMedia
import java.io.File
import java.nio.file.Files

/** Prepares commands inside the caller's existing Job/PTY; never binds a Service or starts a process. */
internal object ProotGuestMedia {
    data class Prepared(
        val bindings: List<String>,
        val available: Boolean,
    ) {
        fun path(previous: String?): String =
            if (available) {
                GuestMedia.path(previous)
            } else {
                previous
                    ?: GuestMedia.DEFAULT_PATH
            }
    }

    fun prepare(
        context: Context,
        temporary: File,
    ): Prepared {
        val native = File(context.applicationInfo.nativeLibraryDir)
        // The optional bridge must not make unrelated commands fail on unsupported ABIs.
        if (!File(native, "libhelix_ffmpeg.so").isFile) {
            return Prepared(emptyList(), false)
        }
        val commands = Files.createTempDirectory(temporary.toPath(), "media-cli-").toFile()
        context.assets.open("runtime/media/README.md").use { input ->
            File(commands, "README.md").outputStream().use { input.copyTo(it) }
        }
        GuestMedia.programs.forEach { program ->
            val script = File(commands, program)
            script.writeText(GuestMedia.script(program), Charsets.UTF_8)
            // PRoot and the private Runtime share the app UID; other UIDs need no access.
            setCommandPermissions(script)
        }
        return Prepared(GuestMedia.bindings(native.path, commands.path), true)
    }

    internal fun setCommandPermissions(file: File) {
        Files.setPosixFilePermissions(
            file.toPath(),
            java.nio.file.attribute.PosixFilePermissions
                .fromString("rwx------"),
        )
    }
}
