package com.hilex.app.proot

import com.helix.runtime.proot.core.JobArchiveLimits
import com.helix.runtime.proot.ipc.ProotJobCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile

class LinuxMediaTransferTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun preparingMediaBeyondTheArchiveLimitKeepsTheOriginalFileAndCreatesNoCopy() {
        val root = temporary.newFolder("media").canonicalFile
        val source = root.resolve("large.pcm")
        RandomAccessFile(source, "rw").use {
            it.setLength(JobArchiveLimits.MAX_SINGLE_FILE_BYTES + 1)
            it.writeByte(42)
        }
        val resolver = LinuxLiveWorkspace({ root }) { listOf(root) }
        val call =
            LinuxRunTool.ParsedLinuxCall(
                "call",
                "turn",
                "session",
                ProotJobCommand.Script("true"),
                "",
                emptyMap(),
                listOf("scope:ws:media/large.pcm"),
                1000,
                workspaceReference = "scope:ws:media",
            )
        val prepared = resolver.prepare(call)
        assertEquals(root.path, prepared.resolvedWorkspacePath)
        assertEquals(call.inputReferences, prepared.inputReferences)
        assertEquals(listOf(source), root.listFiles()!!.toList())
        assertEquals(JobArchiveLimits.MAX_SINGLE_FILE_BYTES + 1, source.length())
        assertTrue(source.inputStream().use { it.read() == 42 })
    }
}
