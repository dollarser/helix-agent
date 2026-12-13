package com.hilex.app.plugin

import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.UUID

class PluginSkillPackagesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun cleanupKeepsOnlyCommittedPublicationWithinEachOwner() {
        val root = temp.newFolder().toPath()
        val publication = UUID.randomUUID().toString()
        val record =
            InstalledPlugin(
                "conn-live",
                "Plugin",
                "package",
                "package-hash",
                emptyList(),
                listOf(SkillKey(SkillSource.USER_IMPORTED, "guide", "conn-live")),
                emptyList(),
                "package:live",
                1,
                true,
                skillPublication = publication,
            )
        val restored = decode(encode(record))
        assertEquals(publication, restored.skillPublication)
        val active = Files.createDirectories(root.resolve(".packages/conn-live/$publication/guide"))
        val abandoned = Files.createDirectories(root.resolve(".packages/conn-live/${UUID.randomUUID()}/guide"))
        val retired = Files.createDirectories(root.resolve(".packages/conn-gone/$publication/guide"))
        val independent = Files.createDirectories(root.resolve("guide"))

        cleanPluginPackages(root, listOf(restored))

        assertTrue(Files.exists(active))
        assertFalse(Files.exists(abandoned))
        assertFalse(Files.exists(retired))
        assertTrue(Files.exists(independent))
    }
}
