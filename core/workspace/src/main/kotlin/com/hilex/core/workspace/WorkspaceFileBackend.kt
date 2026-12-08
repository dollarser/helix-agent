package com.hilex.core.workspace

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Low-level file access, shared by user operations and already-authorized tool execution. */
interface WorkspaceFileBackend {
    fun validateMutation(path: String)

    fun stat(path: String): WorkspaceFileInfo?

    fun children(path: String): List<String>

    fun read(path: String): InputStream

    fun create(
        path: String,
        directory: Boolean,
    )

    /** Open only the newly created document. A detected pre-creation collision throws [WriteDestinationExists]. */
    fun createNewOutput(path: String): OutputStream = throw IOException("Exclusive document creation unavailable")

    fun write(path: String): OutputStream

    fun rename(
        path: String,
        destination: String,
    )

    fun delete(path: String)
}

data class WorkspaceFileInfo(
    val directory: Boolean,
    val size: Long,
    val supportsWrite: Boolean = true,
)

/** A create-only write found an occupied name before writing any target bytes. */
class WriteDestinationExists : IOException("Write destination already exists")
