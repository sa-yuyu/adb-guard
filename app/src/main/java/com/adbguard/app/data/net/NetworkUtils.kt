package com.adbguard.app.data.net

import com.adbguard.app.domain.model.NetworkAddressInfo
import com.adbguard.app.domain.model.ProxyConfig
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import kotlin.random.Random

object NetworkUtils {

    fun getLocalIpv4Addresses(): List<NetworkAddressInfo> {
        val list = ArrayList<NetworkAddressInfo>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name
                // Skip cellular data interfaces where inbound LAN ADB makes no sense unless needed
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("dummy")) {
                    continue
                }
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        val label = when {
                            name.startsWith("wlan") -> "Wi-Fi ($name)"
                            name.startsWith("ap") || name.startsWith("swlan") -> "热点 ($name)"
                            name.startsWith("eth") || name.startsWith("rndis") || name.startsWith("usb") -> "有线/USB 网络 ($name)"
                            name.startsWith("tun") || name.startsWith("wg") || name.startsWith("tailscale") -> "VPN ($name)"
                            else -> name
                        }
                        list.add(NetworkAddressInfo(name, ip, label))
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore interface enumeration errors
        }
        return list.sortedWith(
            compareBy<NetworkAddressInfo> {
                when {
                    it.interfaceName.startsWith("wlan") -> 0
                    it.interfaceName.startsWith("ap") || it.interfaceName.startsWith("swlan") -> 1
                    it.interfaceName.startsWith("eth") -> 2
                    it.interfaceName.startsWith("tun") || it.interfaceName.startsWith("wg") -> 3
                    else -> 4
                }
            }.thenBy { it.address }
        )
    }

    /**
     * Picks an unused TCP port in [20000, 31999], avoiding listenPort.
     */
    fun pickFreeInternalPort(excludePort: Int): Int {
        repeat(80) {
            val candidate = Random.nextInt(
                ProxyConfig.AUTO_INTERNAL_PORT_MIN,
                ProxyConfig.AUTO_INTERNAL_PORT_MAX + 1
            )
            if (candidate != excludePort && isPortAvailable(candidate)) {
                return candidate
            }
        }
        // Fallback linear probe
        for (port in ProxyConfig.AUTO_INTERNAL_PORT_MIN..ProxyConfig.AUTO_INTERNAL_PORT_MAX) {
            if (port != excludePort && isPortAvailable(port)) {
                return port
            }
        }
        throw IllegalStateException("无法在 20000-31999 范围内找到空闲内部端口")
    }

    fun isPortAvailable(port: Int): Boolean {
        return try {
            ServerSocket(port).use {
                it.reuseAddress = true
                true
            }
        } catch (_: Exception) {
            false
        }
    }
}
