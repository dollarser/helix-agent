package com.helix.app.proot

import com.helix.tools.framework.ExecutionOwnership
import com.helix.tools.framework.ExecutionOwnership.Inventory
import com.helix.tools.framework.ExecutionOwnership.Owner
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.UTFDataFormatException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

internal class ExecutionControlUnreadable : IllegalStateException("Execution control record is unreadable")

/** Host admission identity only. Runtime receives bound identities over IPC and never writes this file. */
internal class ExecutionOwnershipStore private constructor(
    internal val file: File,
    private val sharedRegistry: Boolean,
    private val bootCount: () -> Int,
    private val evidenceDirectory: File,
) : ExecutionOwnership.Store {
    constructor(file: File) : this(file, false, { -1 }, requireNotNull(file.parentFile))

    override fun owners(): Set<Owner> = inventory().owners

    override fun inventory(): Inventory = synchronized(lock) { readLocked().inventory }

    override fun admissionInventory(): Inventory =
        synchronized(lock) {
            val record = readLocked()
            if (record.inventory.hasUnknownOwners && record.witness < 0) {
                val boot = bootCount()
                if (boot >= 0) writeLocked(record.copy(witness = boot))
            }
            record.inventory
        }

    override fun update(
        expected: Set<Owner>,
        replacement: Set<Owner>,
    ): Boolean = replaceLocked(replacement) { it.owners == expected }

    override fun update(
        expected: Inventory,
        replacement: Set<Owner>,
    ): Boolean = replaceLocked(replacement) { it == expected }

    private data class Record(
        val inventory: Inventory,
        val corruptOriginal: Boolean = false,
        val witness: Int = -1,
    )

    private fun replaceLocked(
        replacement: Set<Owner>,
        matches: (Inventory) -> Boolean,
    ): Boolean =
        synchronized(lock) {
            val before = readLocked()
            if (!matches(before.inventory)) return@synchronized false
            writeLocked(before.copy(inventory = before.inventory.copy(owners = replacement)))
            true
        }

    private fun writeLocked(record: Record) {
        val inventory = record.inventory
        val parent = requireNotNull(file.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { "execution admission directory unavailable" }
        val temporary = File.createTempFile("ownership-", ".pending", parent)
        try {
            FileOutputStream(temporary).use { stream ->
                val data = DataOutputStream(stream.buffered())
                data.writeInt(VERSION)
                data.writeInt(inventory.owners.size)
                inventory.owners.sortedWith(compareBy({ it.executionId }, { it.generation })).forEach {
                    require(it.executionId.length <= MAX_ID_CHARS && it.generation.length <= MAX_ID_CHARS)
                    data.writeUTF(it.executionId)
                    data.writeUTF(it.generation)
                }
                if (inventory.hasUnknownOwners) {
                    data.writeByte(UNKNOWN_TRAILER)
                    data.writeInt(if (record.witness >= 0) record.witness else bootCount().coerceAtLeast(-1))
                }
                data.flush()
                stream.fd.sync()
            }
            if (record.corruptOriginal) archiveOriginal(file, evidenceDirectory)
            Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            temporary.delete()
        }
    }

    private fun readLocked(): Record {
        requireAdmissionDirectory(requireNotNull(file.parentFile))
        val path = file.toPath()
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return Record(Inventory(emptySet()))
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw ExecutionControlUnreadable()
        val inventory =
            FileInputStream(file).buffered().use { input ->
                try {
                    decode(DataInputStream(input))
                } catch (_: EOFException) {
                    null
                } catch (_: UTFDataFormatException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
        return when {
            inventory != null -> inventory
            sharedRegistry -> Record(Inventory(windowOwnersLocked(), hasUnknownOwners = true), corruptOriginal = true)
            else -> throw ExecutionControlUnreadable()
        }
    }

    private fun decode(data: DataInputStream): Record {
        val owners = mutableSetOf<Owner>()
        require(data.readInt() == VERSION)
        val count = data.readInt()
        require(count >= 0)
        // Read incrementally. A corrupt count never determines an allocation or consumes an execution slot.
        repeat(count) {
            val owner = Owner(data.readUTF(), data.readUTF())
            require(owner.executionId.length <= MAX_ID_CHARS && owner.generation.length <= MAX_ID_CHARS)
            require(owners.add(owner))
        }
        val first = data.read()
        if (first < 0) return Record(Inventory(owners))
        require(sharedRegistry && first == UNKNOWN_TRAILER)
        val witness = data.readInt()
        require(witness >= -1 && data.read() == -1)
        val mayRun = witness < 0 || bootCount() <= witness
        return Record(Inventory(owners, hasUnknownOwners = true, unknownMayBeRunning = mayRun), witness = witness)
    }

    private fun windowOwnersLocked(): Set<Owner> {
        val owners = mutableSetOf<Owner>()
        val directory = File(file.parentFile, "terminals")
        requireAdmissionDirectory(directory)
        if (!Files.notExists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            checkNotNull(directory.listFiles()) { "Terminal identities unavailable" }
                .filter { it.name.endsWith(".owner") && Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
                .forEach { binding ->
                    try {
                        ExecutionOwnershipStore(binding).owners().singleOrNull()?.let(owners::add)
                    } catch (_: ExecutionControlUnreadable) {
                        // Keep the unrecognizable binding in place. Only an exact identity can be reconciled.
                    }
                }
        }
        return owners
    }

    companion object {
        fun shared(
            file: File,
            evidenceDirectory: File = requireNotNull(file.parentFile),
            bootCount: () -> Int = { -1 },
        ): ExecutionOwnershipStore = ExecutionOwnershipStore(file, true, bootCount, evidenceDirectory)

        internal fun requireAdmissionDirectory(directory: File) {
            val root = if (directory.name == "terminals") requireNotNull(directory.parentFile) else directory
            listOf(root, directory).forEach { entry ->
                val path = entry.toPath()
                if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                ) {
                    throw ExecutionControlUnreadable()
                }
            }
        }

        private val lock = Any()
        private const val VERSION = 1
        private const val MAX_ID_CHARS = 128
        private const val UNKNOWN_TRAILER = 0x3F // ?
    }
}

private fun archiveOriginal(
    file: File,
    evidenceDirectory: File,
) {
    // Sync an independent original before publishing the recovered inventory. A retry after interruption
    // may leave an extra evidence copy, but never publishes recovery ahead of the original bytes.
    check(evidenceDirectory.isDirectory || evidenceDirectory.mkdirs())
    check(Files.isDirectory(evidenceDirectory.toPath(), LinkOption.NOFOLLOW_LINKS))
    val original = File.createTempFile("ownership-", ".unknown", evidenceDirectory)
    FileOutputStream(original).use { output ->
        file.inputStream().use { it.copyTo(output) }
        output.fd.sync()
    }
}
