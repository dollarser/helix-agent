package com.helix.runtime.proot.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class AndroidTerminalCommandsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun suRequiresAnExecutableAndroidPath() {
        val folder = temporary.newFolder()
        val command = File(folder, "su").apply { writeText("fixture") }
        assertNull(AndroidTerminalCommands.findSu(listOf(folder.path)))
        assertTrue(command.setExecutable(true, true))
        assertEquals(command, AndroidTerminalCommands.findSu(listOf("", ".", folder.path)))
    }

    @Test fun extractedLoaderIsReadOnlyAndUsesTheVerifiedArchiveBytes() {
        val payload = "loader fixture".toByteArray()
        val cache = temporary.newFolder()
        ZipFile(archive("assets/rish_shizuku.dex", payload)).use { manager ->
            val target = AndroidTerminalCommands.extractLoader(manager, cache)
            assertFalse(PosixFilePermission.OWNER_WRITE in Files.getPosixFilePermissions(target.toPath()))
            assertEquals(target, AndroidTerminalCommands.extractLoader(manager, cache))
            assertArrayEquals(payload, target.readBytes())
            assertEquals(listOf(target), cache.listFiles()!!.toList())
        }
    }

    @Test(expected = IOException::class)
    fun missingManagerAssetRaisesFailure() {
        ZipFile(archive("classes.dex", byteArrayOf(1))).use {
            AndroidTerminalCommands.extractLoader(it, temporary.newFolder())
        }
    }

    @Test(expected = IOException::class)
    fun oversizedManagerAssetIsRejectedBeforeWritingCache() {
        val cache = temporary.newFolder()
        try {
            ZipFile(archive("assets/rish_shizuku.dex", ByteArray(1024 * 1024 + 1))).use {
                AndroidTerminalCommands.extractLoader(it, cache)
            }
        } finally {
            assertTrue(cache.listFiles()!!.isEmpty())
        }
    }

    private fun archive(
        entry: String,
        bytes: ByteArray,
    ): File =
        temporary.newFile().apply {
            ZipOutputStream(outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry(entry))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
}
