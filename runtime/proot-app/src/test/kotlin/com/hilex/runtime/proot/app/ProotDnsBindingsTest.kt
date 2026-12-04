package com.hilex.runtime.proot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.nio.file.Files

class ProotDnsBindingsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun eachLaunchUsesOnlyItsNetworksAddressesWithoutUpdatingAnEarlierGuest() {
        val root = folder.newFolder()
        val config =
            root.resolve("etc/resolv.conf").apply {
                parentFile!!.mkdir()
                createNewFile()
            }
        val temp = folder.newFolder()
        val first = InetAddress.getByAddress(byteArrayOf(10, 0, 2, 3))
        val next = InetAddress.getByAddress(ByteArray(16) { if (it == 15) 7 else 0 })

        fun launch(vararg addresses: InetAddress) =
            generated(
                ProotDnsBindings.prepare(root, temp) {
                    ProotDnsBindings.NetworkDns(addresses.toList(), privateDns = false, vpn = false)
                },
            )
        val old = launch(first, first)
        val fresh = launch(next)
        assertNotEquals(old, fresh)
        assertEquals("nameserver ${first.hostAddress}\n", old.readText())
        assertEquals("nameserver ${next.hostAddress}\n", fresh.readText())
        assertEquals("", config.readText())
        assertEquals(emptyList<String>(), ProotDnsBindings.prepare(root, temp) { null })
    }

    @Test fun protectedNetworksNeverPublishPlaintextNameservers() {
        val root = folder.newFolder()
        root.resolve("etc/resolv.conf").apply {
            parentFile!!.mkdir()
            createNewFile()
        }
        for ((privateDns, vpn) in listOf(true to false, false to true)) {
            val args =
                ProotDnsBindings.prepare(root, folder.newFolder()) {
                    ProotDnsBindings.NetworkDns(listOf(InetAddress.getLoopbackAddress()), privateDns, vpn)
                }
            assertFalse(generated(args).readText().contains("nameserver"))
        }
    }

    @Test fun missingCustomAndSymlinkConfigurationsAreNeverReplaced() {
        val root = folder.newFolder()
        val temp = folder.newFolder()
        val conf = root.resolve("etc/resolv.conf")

        fun checkUntouched() =
            assertEquals(
                emptyList<String>(),
                ProotDnsBindings.prepare(root, temp) {
                    error("unexpected network query")
                },
            )
        checkUntouched()
        conf.parentFile!!.mkdir()
        conf.writeText("# user configuration\n")
        checkUntouched()
        assertEquals("# user configuration\n", conf.readText())
        check(conf.delete())
        Files.createSymbolicLink(conf.toPath(), folder.newFile().toPath())
        checkUntouched()
    }

    private fun generated(arguments: List<String>): File {
        assertEquals("-b", arguments.first())
        assertEquals("/etc/resolv.conf", arguments.last().substringAfter(':'))
        return File(arguments.last().substringBefore(':'))
    }
}
