package com.hilex.app.skills

import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillSource
import com.hilex.tools.framework.ExecutableToolCall
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.time.Instant

class SkillRunPreparationsTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = SkillKey(SkillSource.USER_IMPORTED, "fixture", "plugin")
    private val call =
        ExecutableToolCall(
            "call",
            "skills_run",
            "1",
            JsonObject(emptyMap()),
            ExecutionTargetType.LOCAL_PROOT,
            Instant.MAX,
            NoCancellation,
            sessionId = "session",
            turnId = "turn",
        )

    @Test fun exactCallReadsItsOriginalCopyAndTerminalCleanupRemovesIt() {
        val cache = temp.newFolder().toPath()
        val source = temp.newFile().toPath()
        Files.write(source, byteArrayOf(1))
        val lease =
            SkillRunPreparations.stage(cache, "session", "turn", "call", key) { directory ->
                Files.copy(source, directory.resolve("script"))
            }
        Files.write(source, byteArrayOf(2))
        val prepared = SkillRunPreparations.requireDirectory(cache, call, key)
        lease.use {
            assertEquals(listOf<Byte>(1), Files.readAllBytes(prepared.resolve("script")).toList())
            for (wrong in listOf(
                call.copy(toolCallId = "other"),
                call.copy(turnId = "other"),
                call.copy(sessionId = "other"),
            )) {
                assertThrows(
                    IllegalArgumentException::class.java,
                ) { SkillRunPreparations.requireDirectory(cache, wrong, key) }
            }
            assertThrows(IllegalArgumentException::class.java) {
                SkillRunPreparations.requireDirectory(cache, call, key.copy(ownerId = "other"))
            }
            assertThrows(IllegalArgumentException::class.java) {
                SkillRunPreparations.stage(cache, "session", "turn", "call", key) { }
            }
        }
        assertFalse(Files.exists(prepared))
        assertThrows(IllegalArgumentException::class.java) { SkillRunPreparations.requireDirectory(cache, call, key) }
    }

    @Test fun orphanAndPartialCopiesNeverBecomeExecutable() {
        val cache = temp.newFolder().toPath()
        val orphan = Files.createDirectories(cache.resolve("skill-run-preparations/orphan"))
        assertThrows(IllegalArgumentException::class.java) { SkillRunPreparations.requireDirectory(cache, call, key) }
        assertFalse(Files.exists(orphan))
        assertThrows(IllegalArgumentException::class.java) {
            SkillRunPreparations.stage(cache, "session", "turn", "call", key) {
                Files.write(it.resolve("partial"), byteArrayOf(1))
                throw IllegalArgumentException("unsafe source")
            }
        }
        assertEquals(0L, Files.list(orphan.parent).use { it.count() })
        assertThrows(IllegalArgumentException::class.java) { SkillRunPreparations.requireDirectory(cache, call, key) }
    }
}
