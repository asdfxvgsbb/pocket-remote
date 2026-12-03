package com.pocketremote.app.net

import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

object NetUtils {

    /** 取本机局域网 IPv4，优先 wlan0 */
    fun localIpv4(): String? {
        val interfaces = try {
            Collections.list(NetworkInterface.getNetworkInterfaces())
        } catch (e: Exception) {
            return null
        }
        val candidates = mutableListOf<Pair<String, String>>()
        for (nif in interfaces) {
            if (!nif.isUp || nif.isLoopback) continue
            for (addr in Collections.list(nif.inetAddresses)) {
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    candidates.add(nif.name to (addr.hostAddress ?: continue))
                }
            }
        }
        return (candidates.firstOrNull { it.first.startsWith("wlan") } ?: candidates.firstOrNull())?.second
    }

    /** 输入是不是 IPv4 / IP:端口 形式（局域网直连） */
    fun looksLikeAddress(input: String): Boolean {
        val host = input.substringBefore(':').trim()
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { it.isNotEmpty() && it.length <= 3 && it.toIntOrNull() in 0..255 }
    }

    fun normalizeAddress(input: String): String {
        val trimmed = input.trim()
        return if (trimmed.contains(':')) trimmed else "$trimmed:8686"
    }
}
