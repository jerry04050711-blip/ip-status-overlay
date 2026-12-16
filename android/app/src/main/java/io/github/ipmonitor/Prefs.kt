package io.github.ipmonitor

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class OverlayStyle { SIMPLE, FULL }

enum class TextSize(val sp: Float) { SMALL(12f), MEDIUM(15f), LARGE(18f) }

data class MonitorSettings(
    val showPublicIp: Boolean = true,
    val showConnInfo: Boolean = true,
    val showLatency: Boolean = true,
    val queryIp: Boolean = false,
    val queryGeo: Boolean = false,
    val probeLatency: Boolean = false,
    val ipChangeAlert: Boolean = false,
    val epoch: Long = 0,
    val ipPollSeconds: Int = 30,
    val latencyPollSeconds: Int = 5,
    val x: Int = 24,
    val y: Int = 120,
    val opacity: Float = 0.85f,
    val textSize: TextSize = TextSize.MEDIUM,
    val overlayStyle: OverlayStyle = OverlayStyle.SIMPLE,
    val expanded: Boolean = false
) {
    fun consent(key: String, value: Boolean): MonitorSettings {
        val next = when (key) {
            "queryIp" -> copy(queryIp = value, queryGeo = value && queryGeo, ipChangeAlert = value && ipChangeAlert)
            "queryGeo" -> copy(queryGeo = queryIp && value)
            "probeLatency" -> copy(probeLatency = value)
            "ipChangeAlert" -> copy(ipChangeAlert = queryIp && value)
            else -> error("未知選項")
        }
        return if (next == this) this else next.copy(epoch = epoch + 1)
    }
}

class Prefs(context: Context) {
    private val storage = context.getSharedPreferences("monitor", Context.MODE_PRIVATE)
    // 授權只存在記憶體。升級時不得把舊版的顯示或提醒偏好當成授權。
    private var session = MonitorSettings()
    internal var onConsentChange: (() -> Unit)? = null
    private fun read() = MonitorSettings(
        showPublicIp = storage.getBoolean("showPublicIp", true),
        showConnInfo = storage.getBoolean("showConnInfo", true),
        showLatency = storage.getBoolean("showLatency", true),
        queryIp = session.queryIp, queryGeo = session.queryGeo, probeLatency = session.probeLatency,
        ipChangeAlert = session.ipChangeAlert, epoch = session.epoch,
        ipPollSeconds = storage.getInt("ipPollSeconds", 30).takeIf { it in IP_INTERVALS } ?: 30,
        latencyPollSeconds = storage.getInt("latencyPollSeconds", 5).takeIf { it in LATENCY_INTERVALS } ?: 5,
        x = storage.getInt("x", 24), y = storage.getInt("y", 120),
        opacity = storage.getFloat("opacity", .85f).coerceIn(.4f, 1f),
        textSize = TextSize.entries.firstOrNull { it.name == storage.getString("textSize", null) }
            ?: TextSize.MEDIUM,
        overlayStyle = OverlayStyle.entries.firstOrNull { it.name == storage.getString("overlayStyle", null) }
            ?: OverlayStyle.SIMPLE,
        expanded = storage.getBoolean("expanded", false)
    )
    private val mutable = MutableStateFlow(read())
    val settings: StateFlow<MonitorSettings> = mutable.asStateFlow()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> mutable.value = read() }
    init { storage.registerOnSharedPreferenceChangeListener(listener) }
    fun setFlag(key: String, value: Boolean) {
        if (key !in setOf("showPublicIp", "showConnInfo", "showLatency")) {
            val next = session.consent(key, value)
            if (next != session) {
                session = next
                onConsentChange?.invoke()
                mutable.value = read()
            }
            return
        }
        storage.edit().putBoolean(key, value).apply()
    }
    fun setIpInterval(seconds: Int) {
        require(seconds in IP_INTERVALS)
        storage.edit().putInt("ipPollSeconds", seconds).apply()
    }
    fun setLatencyInterval(seconds: Int) {
        require(seconds in LATENCY_INTERVALS)
        storage.edit().putInt("latencyPollSeconds", seconds).apply()
    }
    fun setPosition(x: Int, y: Int) { storage.edit().putInt("x", x).putInt("y", y).apply() }
    fun setOpacity(value: Float) { storage.edit().putFloat("opacity", value.coerceIn(.4f, 1f)).apply() }
    fun setTextSize(value: TextSize) { storage.edit().putString("textSize", value.name).apply() }
    fun setOverlayStyle(value: OverlayStyle) { storage.edit().putString("overlayStyle", value.name).apply() }
    fun setExpanded(value: Boolean) { storage.edit().putBoolean("expanded", value).apply() }
    companion object {
        val IP_INTERVALS = listOf(15, 30, 60, 120)
        val LATENCY_INTERVALS = listOf(3, 5, 10)
    }
}
