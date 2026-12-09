package com.hilex.runtime.proot.core.tools

import com.hilex.runtime.proot.core.ElfLoaderAlignChecker
import com.hilex.runtime.proot.core.RootFsCompression
import com.hilex.runtime.proot.core.RuntimeAbi
import com.hilex.runtime.proot.core.RuntimeLockCodec
import com.hilex.runtime.proot.core.TarStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import kotlin.system.exitProcess

/**
 * Build-time runtime asset gate (HXA-081). One JVM entry point used by
 * `scripts/build-proot-assets.sh` over the SAME [ElfLoaderAlignChecker] the on-device
 * explicit installation diagnostics use.
 *
 * Usage:
 *   asset-gate --min-align <bytes> --expect-machine <EM> [--expect-sha256 <sha256> <file>]* <path>...
 *
 * `<path>` may be a file or a directory (walked recursively, deterministic sorted order).
 * Every ELF found must: be structurally valid, have `e_machine == --expect-machine`, and
 * every `PT_LOAD` segment aligned to at least `--min-align`. Non-ELF files are skipped
 * (scripts, text, tarballs). An explicit `--expect-sha256 <sha256> <file>` pair must match
 * the file's SHA-256 (canonical lowercase hex). Exit 0 = pass, 1 = violation, 2 = usage.
 * The report is printed deterministically (sorted paths, one line per finding) so the
 * completion record can quote it verbatim.
 */
fun main(args: Array<String>) {
    if (args.firstOrNull() == "--packaged-runtime") {
        val abi = RuntimeLockCodec.parse(File(args[1]).readText()).abi
        printReport(checkPackagedRuntime(abi, File(args[2]), args.drop(3)))
    }
    val options = parseArgs(args)
    val report = runGate(options)
    printReport(report)
}

internal fun checkPackagedRuntime(
    abi: RuntimeAbi,
    rootfsDirectory: File,
    nativePaths: List<String>,
): GateReport {
    val rootfs = rootfsDirectory.listFiles().orEmpty().single { it.name.endsWith(".tar.xz") }
    val machine =
        when (abi) {
            RuntimeAbi.ARM64_V8A -> ElfLoaderAlignChecker.MACHINE_AARCH64
            RuntimeAbi.X86_64 -> ElfLoaderAlignChecker.MACHINE_X86_64
        }
    val options = GateOptions(ElfLoaderAlignChecker.PAGE_SIZE_16KIB, machine, emptyMap(), nativePaths)
    val stats = ElfStats()
    val violations = mutableListOf<String>()
    RootFsCompression.open { rootfs.inputStream() }.use { stream ->
        TarStream.scan(stream) { name, bytes -> scanBytes(name, bytes, options, stats, violations) }
    }
    if (stats.elfCount == 0) violations += "no ELF in ${rootfs.name}"
    return runGate(options, stats, violations, requireElf = true)
}

private data class GateOptions(
    val minAlign: Long,
    val expectMachine: Long?,
    val expectSha256: Map<String, String>, // path -> sha256
    val paths: List<String>,
)

internal data class GateReport(
    val elfCount: Int,
    val minSeen: Long,
    val violations: List<String>,
)

private class ElfStats {
    var elfCount = 0
    var minSeen = Long.MAX_VALUE
}

private val SHA256_REGEX = Regex("[0-9a-f]{64}")

private fun parseArgs(args: Array<String>): GateOptions {
    var minAlign: Long = ElfLoaderAlignChecker.PAGE_SIZE_16KIB
    var expectMachine: Long? = null
    val expectSha256 = LinkedHashMap<String, String>()
    val paths = mutableListOf<String>()
    var i = 0
    while (i < args.size) {
        when (val arg = args[i]) {
            "--min-align" -> {
                i++
                minAlign = args.getOrNull(i)?.toLongOrNull() ?: usage()
            }

            "--expect-machine" -> {
                i++
                expectMachine = args.getOrNull(i)?.toLongOrNull() ?: usage()
            }

            "--expect-sha256" -> {
                i++
                val sha = args.getOrNull(i) ?: usage()
                i++
                val file = args.getOrNull(i) ?: usage()
                if (!sha.matches(SHA256_REGEX)) usage("expected-sha256 must be 64 lowercase hex chars")
                expectSha256[file] = sha
            }

            else -> {
                paths += arg
            }
        }
        i++
    }
    if (paths.isEmpty()) usage("at least one path is required")
    return GateOptions(minAlign, expectMachine, expectSha256, paths)
}

private fun runGate(
    options: GateOptions,
    stats: ElfStats = ElfStats(),
    violations: MutableList<String> = mutableListOf(),
    requireElf: Boolean = false,
): GateReport {
    for (path in options.paths.sorted()) {
        val file = File(path)
        if (!file.exists()) {
            violations += "missing path: $path"
            continue
        }
        val entries = expand(file)
        if (requireElf && entries.isEmpty()) violations += "no native files: $path"
        for (entry in entries) {
            val count = stats.elfCount
            scanOne(entry, options, stats, violations)
            if (requireElf && stats.elfCount == count) violations += "expected ELF: ${entry.path}"
        }
    }
    return GateReport(stats.elfCount, stats.minSeen, violations)
}

private fun expand(file: File): List<File> =
    if (file.isDirectory) {
        Files.walk(file.toPath()).use { paths ->
            paths
                .filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
                .sorted()
                .iterator()
                .asSequence()
                .map { it.toFile() }
                .toList()
        }
    } else {
        listOf(file)
    }

private fun scanOne(
    file: File,
    options: GateOptions,
    stats: ElfStats,
    violations: MutableList<String>,
) {
    val expected = options.expectSha256[file.path]
    if (expected != null) {
        val actual = sha256Hex(file)
        if (actual != expected) {
            violations += "sha256 mismatch: ${file.path} expected=$expected actual=$actual"
        }
    }
    scanBytes(file.path, file.readBytes(), options, stats, violations)
}

private fun scanBytes(
    label: String,
    bytes: ByteArray,
    options: GateOptions,
    stats: ElfStats,
    violations: MutableList<String>,
) {
    val result = ElfLoaderAlignChecker.scan(bytes)
    if (!result.isElf) return
    stats.elfCount++
    if (result.error != null) {
        violations += "malformed ELF: $label (${result.error})"
        return
    }
    if (options.expectMachine != null && (bytes[4].toInt() != 2 || bytes[5].toInt() != 1)) {
        violations += "ABI: $label expected little-endian ELF64"
    }
    stats.minSeen = minOf(stats.minSeen, result.minLoadAlign)
    if (result.minLoadAlign < options.minAlign) {
        violations += "alignment: $label min PT_LOAD p_align=${result.minLoadAlign} < ${options.minAlign}"
    }
    if (options.expectMachine != null && result.machine != options.expectMachine) {
        violations += "ABI: $label e_machine=${result.machine} != expected ${options.expectMachine}"
    }
}

private fun printReport(report: GateReport) {
    val min = if (report.elfCount > 0) report.minSeen.toString() else "n/a"
    println("asset-gate: scanned ${report.elfCount} ELFs; min PT_LOAD p_align=$min")
    if (report.violations.isEmpty()) {
        println("asset-gate: PASS")
        exitProcess(0)
    }
    report.violations.sorted().forEach { println("asset-gate: VIOLATION $it") }
    println("asset-gate: FAIL (${report.violations.size} violations)")
    exitProcess(1)
}

private fun sha256Hex(file: File): String =
    MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

private fun usage(
    message: String =
        "usage: asset-gate --min-align <bytes> --expect-machine <EM> " +
            "[--expect-sha256 <sha256> <file>]* <path>...",
): Nothing {
    System.err.println(message)
    exitProcess(2)
}
