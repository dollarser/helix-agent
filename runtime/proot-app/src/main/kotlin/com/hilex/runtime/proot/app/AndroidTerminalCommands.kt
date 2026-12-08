package com.hilex.runtime.proot.app

import android.content.Context
import android.content.pm.PackageManager
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Host commands for an explicitly opened manual terminal. Discovery never starts a shell or requests a grant. */
internal object AndroidTerminalCommands {
    private const val MANAGER = "moe.shizuku.privileged.api"
    private const val MANAGER_CERT = "268b5590e868fb08bae7e0ac413564cd1ff88f5ccff74af9dbd0dc918e30db30"
    private const val MAX_LOADER_BYTES = 1024 * 1024

    fun resolve(context: Context): Map<String, List<String>> {
        val root = findSu(System.getenv("PATH").orEmpty().split(File.pathSeparatorChar))
        return mapOf(
            "su" to (root?.let { listOf(it.absolutePath) } ?: unavailable("Android su was not found on this device.")),
            "rish" to rish(context),
        )
    }

    internal fun findSu(path: List<String>): File? =
        (path + listOf("/system/bin", "/system/xbin", "/sbin"))
            .asSequence()
            .filter { File(it).isAbsolute }
            .map { File(it, "su") }
            .firstOrNull { it.isFile && it.canExecute() }

    @Suppress("ReturnCount", "SwallowedException") // Optional manager failures affect only the rish command.
    private fun rish(context: Context): List<String> {
        val pm = context.packageManager
        return try {
            @Suppress("DEPRECATION")
            val info = pm.getApplicationInfo(MANAGER, 0)
            val signer = MANAGER_CERT.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            if (!pm.hasSigningCertificate(MANAGER, signer, PackageManager.CERT_INPUT_SHA256)) {
                return unavailable("The installed Shizuku manager does not have the official signing certificate.")
            }
            val dex = ZipFile(info.sourceDir).use { extractLoader(it, context.codeCacheDir) }
            listOf(
                "/system/bin/env",
                "RISH_APPLICATION_ID=${context.packageName}",
                "RISH_PRESERVE_ENV=0",
                "/system/bin/app_process",
                "-Djava.class.path=${dex.absolutePath}",
                "/system/bin",
                "--nice-name=rish",
                "rikka.shizuku.shell.ShizukuShellLoader",
                // rish retains the server environment. Set only the prompt in the granted interactive shell.
                "-c",
                "ENV=/dev/null PS1=\"\$1\" exec /system/bin/sh -i",
                "sh",
                HOST_DIRECTORY_PROMPT,
            )
        } catch (missing: PackageManager.NameNotFoundException) {
            unavailable("Install and start Shizuku, then open a new terminal.")
        } catch (failure: IOException) {
            unavailable("Cannot prepare the installed Shizuku rish loader. Check the manager and reopen the terminal.")
        } catch (failure: SecurityException) {
            unavailable("Android denied access to the Shizuku rish loader.")
        }
    }

    @Suppress("ThrowsCount") // Report missing, malformed and unwritable loader files as preparation errors.
    internal fun extractLoader(
        manager: ZipFile,
        directory: File,
    ): File {
        val entry = manager.getEntry("assets/rish_shizuku.dex") ?: throw IOException("Missing rish loader")
        if (entry.size !in 1..MAX_LOADER_BYTES.toLong()) throw IOException("Unsupported rish loader size")
        val bytes = ByteArray(entry.size.toInt())
        manager.getInputStream(entry).use { input ->
            java.io.DataInputStream(input).readFully(bytes)
            if (input.read() != -1) throw IOException("Invalid rish loader size")
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val target = File(directory, "rish-$digest.dex")
        val staging = File.createTempFile("rish-", ".tmp", directory)
        try {
            staging.outputStream().use { output ->
                // Android 14 requires read-only dynamic code. Keep the writable descriptor private until publication.
                if (!staging.setReadOnly()) throw IOException("Cannot mark rish loader read-only")
                output.write(bytes)
            }
            Files.move(
                staging.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            return target
        } finally {
            Files.deleteIfExists(staging.toPath())
        }
    }

    private fun unavailable(reason: String): List<String> =
        listOf("/system/bin/sh", "-c", "printf '%s\\n' \"\$1\" >&2; exit 127", "helix-terminal", reason)
}
