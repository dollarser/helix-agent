package com.hilex.runtime.proot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class AndroidSystemBindingsTest {
    @Test fun baseBindingsAreIndependentOfOptionalMountsAndMedia() {
        val available = setOf("/apex", "/system", "/data", "/storage")
        assertEquals(listOf("-b", "/system", "-b", "/apex"), AndroidSystemBindings.arguments(available::contains))
    }

    @Test fun includesOnlySupportedSystemPathsAndTheLinkerConfigFile() {
        val paths =
            listOf("/system", "/apex", "/vendor", "/product", "/system_ext", "/odm", "/linkerconfig/ld.config.txt")
        assertEquals(paths.flatMap { listOf("-b", it) }, AndroidSystemBindings.arguments { true })
    }

    @Test fun onlyPrimaryGetsTheAliasAndNoGrantAddsNothing() {
        val primary = File("/storage/emulated/12")
        val secondary = File("/storage/1234-abcd")
        assertEquals(emptyList<String>(), ProotPathAccess.volumeBindings(emptyList()))
        assertEquals(
            listOf("-b", "$secondary:$secondary", "-b", "$primary:$primary", "-b", "$primary:/sdcard"),
            ProotPathAccess.volumeBindings(listOf(secondary to false, primary to true)),
        )
        assertThrows(IllegalArgumentException::class.java) {
            ProotPathAccess.volumeBindings(listOf(primary to true, secondary to true))
        }
    }

    @Test fun missingRequiredDirectoryFailsPreparation() {
        for (missing in listOf("/system", "/apex")) {
            assertThrows(IllegalStateException::class.java) { AndroidSystemBindings.arguments { it != missing } }
        }
    }
}
