package io.github.ipmonitor

import android.content.Context
import java.text.DateFormat
import java.util.Date
import java.util.Locale

object StatusText {
    fun connection(context: Context, type: ConnType): String = context.getString(connectionLabel(type))

    private fun connectionLabel(type: ConnType): Int = when (type) {
        ConnType.WIFI -> R.string.wifi
        ConnType.CELLULAR -> R.string.cellular
        ConnType.ETHERNET -> R.string.ethernet
        ConnType.OTHER -> R.string.other
        ConnType.NONE -> R.string.no_network
    }
    fun time(millis: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
        .format(Date(millis))
    fun expanded(context: Context, s: NetState, p: MonitorSettings): String {
        val unknown = context.getString(R.string.unknown)
        return buildList {
            if (p.queryIp && p.showPublicIp) {
                add(context.getString(R.string.public_line, s.publicIp ?: context.getString(R.string.waiting)))
                s.ipCheckedAtMillis?.let { add(context.getString(R.string.checked_at, time(it))) }
                if (p.queryGeo) add(context.getString(R.string.geo_line, s.country ?: s.countryCode?.let { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.TRADITIONAL_CHINESE) } ?: unknown, s.countryCode ?: unknown, s.isp ?: unknown))
            }
            if (p.showConnInfo) add(context.getString(R.string.conn_line,
                connection(context, s.connType), context.getString(if (s.vpnActive) R.string.vpn_on else R.string.vpn_off),
                s.localIp ?: unknown))
            if (p.probeLatency && p.showLatency) add(context.getString(R.string.latency_line,
                s.latencyMs?.let { context.getString(R.string.latency_value, it) } ?: unknown))
            if (p.ipChangeAlert) add(context.getString(R.string.last_change,
                s.lastIpChangeAtMillis?.let(::time) ?: context.getString(R.string.never)))
            if (isEmpty()) add(context.getString(R.string.all_off))
        }.joinToString("\n")
    }
    fun simple(context: Context, s: NetState, p: MonitorSettings): String = SimpleLine.build(
        connTitle = connection(context, s.connType), ip = s.publicIp,
        latency = s.latencyMs?.let { context.getString(R.string.latency_value, it) },
        connIsNone = s.connType == ConnType.NONE,
        showConn = p.showConnInfo, showIP = p.queryIp && p.showPublicIp, showLatency = p.probeLatency && p.showLatency,
        waiting = context.getString(R.string.waiting), allOff = context.getString(R.string.all_off)
    )
    fun compact(context: Context, s: NetState, p: MonitorSettings): String =
        compact(s, p, context::getString)

    internal fun compact(s: NetState, p: MonitorSettings, getString: (Int) -> String): String = when {
        !s.online || s.connType == ConnType.NONE -> getString(R.string.no_network)
        p.queryIp && p.showPublicIp -> s.publicIp ?: getString(R.string.waiting)
        p.showConnInfo -> getString(connectionLabel(s.connType))
        else -> getString(R.string.all_off)
    }
    fun color(s: NetState, p: MonitorSettings, now: Long): Int = when {
        !s.online -> 0xFFEF6464.toInt()
        p.ipChangeAlert && s.lastIpChangeAtMillis?.let { now - it in 0..59_999 } == true -> 0xFFFFBF47.toInt()
        else -> 0xFF64D6A1.toInt()
    }
}
