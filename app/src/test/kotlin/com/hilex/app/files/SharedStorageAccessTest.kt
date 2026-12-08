package com.hilex.app.files

import android.os.Environment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class SharedStorageAccessTest {
    @Test fun api29FindsTheReportedVolumeBoundaryWithoutGuessingItsLayout() {
        val root = File("/vendor/user-mounted/card")
        val appFiles = root.resolve("oem/user/helix/files")
        val owned = generateSequence(appFiles) { it.parentFile }.takeWhile { it != root.parentFile }.toSet()
        assertEquals(root, legacyVolumeRoot(appFiles, owned::contains))
        assertNull(legacyVolumeRoot(File("/vendor/user-mounted/card-other/files"), owned::contains))
    }

    @Test fun removedVolumeRelativeSeedOrUnboundedIdentityCannotPublishARoot() {
        assertNull(legacyVolumeRoot(File("/missing/files")) { false })
        assertNull(legacyVolumeRoot(File("relative/files")) { true })
        assertNull(legacyVolumeRoot(File("/mnt/files")) { true })
    }

    @Test fun onlyMountedVolumesAreVisibleAndOnlyReadWriteMountsAreWritable() {
        assertEquals(true, mountedVolumeWritable(Environment.MEDIA_MOUNTED))
        assertEquals(false, mountedVolumeWritable(Environment.MEDIA_MOUNTED_READ_ONLY))
        listOf(Environment.MEDIA_UNMOUNTED, Environment.MEDIA_REMOVED, Environment.MEDIA_CHECKING).forEach {
            assertNull(mountedVolumeWritable(it))
        }
    }
}
