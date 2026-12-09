package com.hilex.runtime.proot.app

import android.content.Context
import com.hilex.runtime.proot.ipc.TerminalWorkspaceUnavailable
import java.io.File
import java.security.MessageDigest

/** Explicit new terminal launch: prepare bundled resources if missing, then bind the actual workspace. */
internal class ProotTerminalLaunch(
    context: Context,
    workspacePath: String,
    sessionId: String,
) {
    val workspace: File
    private val argv: List<String>
    private val environment: Map<String, String>

    init {
        workspace =
            TerminalWorkspaceUnavailable.resolve {
                File(workspacePath).canonicalFile.also { directory ->
                    require(directory.path == workspacePath)
                    ProotPathAccess.verify(context, directory)
                    require(':' !in directory.path && directory.path.none(Char::isISOControl))
                }
            }
        val root = ProotRuntimeInstaller.runtimeRoot(context)
        val install = File(root, ProotRuntimeInstaller.prepareForUse(context))
        val loader = File(context.applicationInfo.nativeLibraryDir, "libhelix_loader.so")
        val digest = MessageDigest.getInstance("SHA-256")
        check(digest.digest(loader.readBytes()).contentEquals(digest.digest(File(install, "bin/loader").readBytes())))
        val temporary = File(install, "tmp/pty-$sessionId").apply { check(isDirectory || mkdirs()) }
        val home = File(install, "home").apply { check(isDirectory || mkdirs()) }
        val media = ProotGuestMedia.prepare(context, temporary)
        val bridge = File(context.applicationInfo.nativeLibraryDir, "libhelix_terminal_bridge.so")
        check(bridge.canExecute()) { "Missing packaged manual terminal bridge" }
        val commands = AndroidTerminalCommands.resolve(context)
        val hostEnvironment =
            androidRuntimeVariables.mapNotNull { key -> System.getenv(key)?.let { "$key=$it" } } +
                listOf("TERM=xterm-256color", "ENV=/dev/null", "PS1=$HOST_DIRECTORY_PROMPT")
        val rootfs = File(install, "rootfs")
        val df = File(temporary, "terminal-df")
        context.assets.open("runtime/terminal/df").use { input -> df.outputStream().use(input::copyTo) }
        ProotGuestMedia.setCommandPermissions(df)
        val bindings =
            listOf(
                "-b",
                "/dev",
                "-b",
                "/proc",
                "-b",
                "${workspace.path}:/workspace",
                "-b",
                "${temporary.path}:/tmp",
                "-b",
                "${home.path}:/root",
                "-b",
                "${bridge.path}:/helix-manual/bin/su",
                "-b",
                "${bridge.path}:/helix-manual/bin/rish",
                "-b",
                "${df.path}:/helix-manual/bin/df",
            ) + AndroidSystemBindings.arguments() + media.bindings +
                ProotAlpineTools.bindings(context.applicationInfo.nativeLibraryDir) +
                ProotPathAccess.shellBindings(context) + ProotDnsBindings.arguments(context, rootfs, temporary)
        val guest =
            listOf("/system/bin/linker64", File(install, "bin/proot").path, "--kill-on-exit", "-0", "-r", rootfs.path) +
                bindings + TerminalMountTable.binding(rootfs, bindings, temporary) +
                listOf("-w", "/workspace", "/bin/bash", "--norc", "-i")
        argv =
            listOf(bridge.path, "--manual-pty") +
            listOf(hostEnvironment, commands.getValue("su"), commands.getValue("rish")).flatMap {
                listOf(it.size.toString()) +
                    it
            } +
            guest
        environment =
            mapOf(
                "HELIX_TERMINAL_ID" to sessionId,
                "PATH" to "/helix-manual/bin:" + media.path("/usr/local/bin:/usr/bin:/bin"),
                "HILEX_FFMPEG_BRIDGE" to if (media.available) "ready-av1-bionic" else "unavailable",
                "TERM" to "xterm-256color",
                "HOME" to "/root",
                "SHELL" to "/bin/bash",
                "PS1" to DIRECTORY_PROMPT,
                "LD_LIBRARY_PATH" to File(install, "bin/lib").path,
                "PROOT_LOADER" to loader.path,
                "PROOT_TMP_DIR" to temporary.path,
            ) + privateBuildEnvironment(temporary)
    }

    fun spawn(): ProotPtyProcess = ProotPtyProcess.spawn(argv, environment)

    private companion object {
        val androidRuntimeVariables =
            listOf(
                "PATH",
                "ANDROID_ROOT",
                "ANDROID_DATA",
                "ANDROID_STORAGE",
                "ANDROID_RUNTIME_ROOT",
                "ANDROID_ART_ROOT",
                "ANDROID_I18N_ROOT",
                "ANDROID_TZDATA_ROOT",
                "BOOTCLASSPATH",
                "DEX2OATBOOTCLASSPATH",
            )
    }
}
