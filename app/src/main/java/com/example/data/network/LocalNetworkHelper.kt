package com.example.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Network
import java.net.Inet4Address

class LocalNetworkHelper(context: Context) {

    private val appContext = context.applicationContext

    @Suppress("DEPRECATION")
    fun findWifiOrLanNetwork(): Network? {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val active = cm.activeNetwork
        if (active != null) {
            val activeCaps = cm.getNetworkCapabilities(active)
            if (activeCaps != null &&
                (activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            ) {
                return active
            }
        }
        return cm.allNetworks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }

    @Suppress("DEPRECATION")
    fun isVpnActive(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return true
        return cm.allNetworks.any { net ->
            cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }

    fun isConnectedToWifiOrLan(): Boolean = findWifiOrLanNetwork() != null

    fun getLocalIpv4Address(): String? {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val network = findWifiOrLanNetwork() ?: cm.activeNetwork ?: return null
        val linkProps = cm.getLinkProperties(network) ?: return null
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

        fun formatRateBps(bytesPerSecond: Long): String {
            if (bytesPerSecond <= 0L) return "0 KB/s"
            val kbps = bytesPerSecond / 1024.0
            val mbps = kbps / 1024.0
            return if (mbps >= 1.0) {
                String.format(java.util.Locale.US, "%.1f MB/s", mbps)
            } else {
                String.format(java.util.Locale.US, "%.0f KB/s", kbps)
            }
        }

        fun computeQuotaSummary(
            plan: com.example.data.model.DataPlanSettings,
            traffic: com.example.data.model.TrafficStats,
            nowMillis: Long = System.currentTimeMillis()
        ): com.example.data.model.QuotaSummary? {
            val quotaGb = plan.quotaGb ?: return null
            if (!plan.isConfigured || !quotaGb.isFinite() || quotaGb <= 0.0 ||
                quotaGb > com.example.data.model.DataPlanSettings.MAX_QUOTA_GB
            ) return null

            val quotaBytesDouble = quotaGb * 1024.0 * 1024.0 * 1024.0
            if (!quotaBytesDouble.isFinite() || quotaBytesDouble <= 0.0 || quotaBytesDouble >= Long.MAX_VALUE.toDouble()) {
                return null
            }
            val quotaBytes = quotaBytesDouble.toLong().coerceAtLeast(1L)
            val renewalDay = plan.renewalDay.coerceIn(1, 31)

            val now = java.util.Calendar.getInstance().apply { timeInMillis = nowMillis }
            val start = (now.clone() as java.util.Calendar).apply {
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            val currentDay = now.get(java.util.Calendar.DAY_OF_MONTH)
            val maxDayThisMonth = start.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
            val effectiveDayThisMonth = renewalDay.coerceAtMost(maxDayThisMonth)

            if (currentDay >= effectiveDayThisMonth) {
                start.set(java.util.Calendar.DAY_OF_MONTH, effectiveDayThisMonth)
            } else {
                start.set(java.util.Calendar.DAY_OF_MONTH, 1)
                start.add(java.util.Calendar.MONTH, -1)
                val prevMax = start.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
                start.set(java.util.Calendar.DAY_OF_MONTH, renewalDay.coerceAtMost(prevMax))
            }

            val nextRenewal = (start.clone() as java.util.Calendar).apply {
                set(java.util.Calendar.DAY_OF_MONTH, 1)
                add(java.util.Calendar.MONTH, 1)
                val nextMax = getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
                set(java.util.Calendar.DAY_OF_MONTH, renewalDay.coerceAtMost(nextMax))
            }

            val dateFmt = java.text.SimpleDateFormat("d/M/yyyy", java.util.Locale.US)
            val startLabel = dateFmt.format(start.time)
            val nextLabel = dateFmt.format(nextRenewal.time)

            if (!traffic.hasMonthlyStats) {
                return com.example.data.model.QuotaSummary(
                    quotaBytes = quotaBytes,
                    renewalDay = renewalDay,
                    cycleStartLabel = startLabel,
                    nextRenewalLabel = nextLabel,
                    hasCycleData = false
                )
            }

            // Only treat remaining balance as confirmed if router reports a cycle start day matching renewalDay
            val routerStartDay = extractDayOfMonth(traffic.monthStartDate)
            val cycleMatched = routerStartDay != null && routerStartDay == start.get(java.util.Calendar.DAY_OF_MONTH)

            val consumed = (traffic.monthDownloadBytes + traffic.monthUploadBytes).coerceAtLeast(0L)
            val remaining = (quotaBytes - consumed).coerceAtLeast(0L)
            val overage = (consumed - quotaBytes).coerceAtLeast(0L)
            val percent = ((consumed.toDouble() / quotaBytes.toDouble()) * 100.0).coerceAtLeast(0.0)

            return com.example.data.model.QuotaSummary(
                quotaBytes = quotaBytes,
                renewalDay = renewalDay,
                cycleStartLabel = startLabel,
                nextRenewalLabel = nextLabel,
                hasCycleData = true,
                isCycleMatchedToRenewalDay = cycleMatched,
                routerMonthStartLabel = traffic.monthStartDate?.takeIf { it.isNotBlank() },
                consumedBytes = consumed,
                remainingBytes = remaining,
                overageBytes = overage,
                usedPercent = percent
            )
        }

        private fun extractDayOfMonth(rawDate: String?): Int? {
            if (rawDate.isNullOrBlank()) return null
            val match = Regex("""^\s*\d{4}[-/](\d{1,2})[-/](\d{1,2})""").find(rawDate)
            if (match != null) {
                return match.groupValues[2].toIntOrNull()?.takeIf { it in 1..31 }
            }
            return null
        }
    }
}
