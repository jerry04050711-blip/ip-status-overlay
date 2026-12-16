package io.github.ipmonitor

enum class ConnType { WIFI, CELLULAR, ETHERNET, OTHER, NONE }

data class NetState(
    val connType: ConnType = ConnType.NONE,
    val vpnActive: Boolean = false,
    val localIp: String? = null,
    val publicIp: String? = null,
    val ipCheckedAtMillis: Long? = null,
    val countryCode: String? = null,
    val country: String? = null,
    val isp: String? = null,
    val latencyMs: Int? = null,
    val online: Boolean = false,
    val lastIpChangeAtMillis: Long? = null,
    val lastUpdatedMillis: Long = 0
)

data class ConnectionSnapshot(
    val connType: ConnType = ConnType.NONE,
    val vpnActive: Boolean = false,
    val localIp: String? = null
) { val available: Boolean get() = connType != ConnType.NONE }

data class IpDetails(
    val ip: String,
    val countryCode: String? = null,
    val country: String? = null,
    val isp: String? = null
)

data class IpHistoryEntry(
    val timeMillis: Long,
    val oldIp: String,
    val newIp: String,
    val country: String?,
    val isp: String?,
    val connType: ConnType,
    val vpnActive: Boolean
)

object SimpleLine {
    fun build(
        connTitle: String, ip: String?, latency: String?, connIsNone: Boolean,
        showConn: Boolean, showIP: Boolean, showLatency: Boolean,
        waiting: String, allOff: String
    ): String {
        if (!showConn && !showIP && !showLatency) return allOff
        if (connIsNone) return connTitle
        return buildList {
            if (showConn) add(connTitle)
            if (showIP) add(ip?.takeIf { it.isNotBlank() } ?: waiting)
            if (showLatency) add(latency ?: "-- ms")
        }.joinToString(" · ")
    }
}

object IpChangeDetector {
    fun changed(previous: String?, current: String?): Boolean =
        !previous.isNullOrBlank() && !current.isNullOrBlank() && previous.trim() != current.trim()
}

class OnlineTracker {
    private var failures = 0
    fun reset() { failures = 0 }
    fun record(latencyMs: Int?): Boolean {
        failures = if (latencyMs == null) (failures + 1).coerceAtMost(3) else 0
        return failures < 3
    }
}
