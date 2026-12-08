package com.hilex.runtime.proot.app

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalMountTableTest {
    @Test fun projectsBackingFilesystemsAndNestedMountsAtGuestNames() {
        val rows =
            listOf(
                "rootfs / ext4 ro 0 0",
                "data /data ext4 rw 0 0",
                "media /storage/emulated fuse rw 0 0",
                "tmpfs /apex tmpfs ro 0 0",
                "loop /apex/example erofs ro 0 0",
                "unrelated /apex-backup ext4 rw 0 0",
                "hidden /bootstrap-apex tmpfs ro 0 0",
            )
        val mappings =
            listOf(
                "/data/app/rootfs" to "/",
                "/storage/emulated/0/项目 src" to "/workspace",
                "/apex" to "/apex",
                "/data/other" to "/含 空格",
            )
        assertEquals(
            listOf(
                "data / ext4 rw 0 0",
                "media /workspace fuse rw 0 0",
                "tmpfs /apex tmpfs ro 0 0",
                "loop /apex/example erofs ro 0 0",
                "data /含\\040空格 ext4 rw 0 0",
            ).joinToString("\n", postfix = "\n"),
            TerminalMountTable.project(rows, mappings),
        )
    }
}
