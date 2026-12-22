package com.example.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address

class LocalNetworkHelper(context: Context) {

    private val appContext = context.applicationContext

    fun isConnectedToWifiOrLan(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun getLocalIpv4Address(): String? {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val activeNetwork = cm.activeNetwork ?: return null
        val linkProps = cm.getLinkProperties(activeNetwork) ?: return null
        return linkProps.linkAddresses
            .mapNotNull { it.address as? Inet4Address }
            .firstOrNull { !it.isLoopbackAddress && isPrivateIpv4(it.hostAddress.orEmpty()) }
            ?.hostAddress
    }

    companion object {
        private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

        fun normalizeHost(raw: String): String {
            return raw.trim()
                .removePrefix("http://")
                .removePrefix("https://")
                .substringBefore("/")
                .substringBefore(":")
                .trim()
        }

        fun isAllowedLocalHost(rawHost: String): Boolean {
            val host = normalizeHost(rawHost).lowercase()
            if (host == "localhost") return true
            return isPrivateIpv4(host)
        }

        fun isPrivateIpv4(host: String): Boolean {
            val match = IPV4_REGEX.matchEntire(host.trim()) ?: return false
            val parts = match.groupValues.drop(1).mapNotNull { it.toIntOrNull() }
            if (parts.size != 4 || parts.any { it !in 0..255 }) return false
            val (a, b, _, _) = parts
            return when {
                a == 192 && b == 168 -> true
                a == 10 -> true
                a == 172 && b in 16..31 -> true
                a == 127 -> true
                else -> false
            }
        }

        fun formatDurationArabic(totalSeconds: Long): String {
            if (totalSeconds <= 0L) return "أقل من دقيقة"
            val days = totalSeconds / 86_400
            val hours = (totalSeconds % 86_400) / 3_600
            val minutes = (totalSeconds % 3_600) / 60
            return buildList {
                if (days > 0) add("$days ي")
                if (hours > 0) add("$hours س")
                if (minutes > 0 || isEmpty()) add("$minutes د")
            }.joinToString(" ")
        }

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 MB"
            val kb = bytes / 1024.0
            val mb = kb / 1024.0
            val gb = mb / 1024.0
            val tb = gb / 1024.0
            return when {
                tb >= 1.0 -> String.format(java.util.Locale.US, "%.2f TB", tb)
                gb >= 1.0 -> String.format(java.util.Locale.US, "%.2f GB", gb)
                mb >= 1.0 -> String.format(java.util.Locale.US, "%.1f MB", mb)
                else -> String.format(java.util.Locale.US, "%.0f KB", kb)
            }
        }
    }
}
