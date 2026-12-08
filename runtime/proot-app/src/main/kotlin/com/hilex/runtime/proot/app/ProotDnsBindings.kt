package com.hilex.runtime.proot.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.LinkOption

/** musl does not consult Android's resolver. Project only a fresh, unprotected default network. */
internal object ProotDnsBindings {
    fun arguments(
        context: Context,
        rootfs: File,
        temporary: File,
    ): List<String> =
        prepare(rootfs, temporary) {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val network = manager.activeNetwork ?: return@prepare null
            val link = manager.getLinkProperties(network) ?: return@prepare null
            val capabilities = manager.getNetworkCapabilities(network) ?: return@prepare null
            val snapshot =
                NetworkDns(
                    servers = link.dnsServers,
                    privateDns = link.isPrivateDnsActive || link.privateDnsServerName != null,
                    // Do not substitute underlying networks or send split-DNS queries outside a VPN.
                    vpn = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                )
            snapshot.takeIf { manager.activeNetwork == network }
        }

    data class NetworkDns(
        val servers: List<InetAddress>,
        val privateDns: Boolean,
        val vpn: Boolean,
    )

    internal fun prepare(
        rootfs: File,
        temporary: File,
        current: () -> NetworkDns?,
    ): List<String> {
        val config = rootfs.resolve("etc/resolv.conf").toPath()
        // A custom file (including comments only), symlink or missing file is not the bundled empty file.
        if (!Files.isRegularFile(config, LinkOption.NOFOLLOW_LINKS) || Files.size(config) != 0L) return emptyList()
        return current()?.let { network -> bind(network, temporary) }.orEmpty()
    }

    private fun bind(
        network: NetworkDns,
        temporary: File,
    ): List<String> {
        val content =
            when {
                network.privateDns || network.vpn -> {
                    "# Automatic guest DNS is unavailable on Private DNS or VPN networks.\n"
                }

                else -> {
                    network.servers
                        .mapNotNull { it.hostAddress }
                        .distinct()
                        .joinToString("") { "nameserver $it\n" }
                }
            }
        if (content.isEmpty()) return emptyList()
        val generated = File.createTempFile("android-dns-", ".conf", temporary)
        generated.writeText(content)
        return listOf("-b", "${generated.path}:/etc/resolv.conf")
    }
}
