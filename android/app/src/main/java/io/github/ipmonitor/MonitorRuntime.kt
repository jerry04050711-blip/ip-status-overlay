package io.github.ipmonitor

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class MonitorRuntime private constructor(context: Context) {
    val prefs = Prefs(context)
    internal var stopMonitoring: (() -> Unit)? = null
    val history = IpHistoryStore(File(context.filesDir, "ip-history.json"))
    internal val mutableState = MutableStateFlow(NetState())
    val state = mutableState.asStateFlow()
    internal val mutableRunning = MutableStateFlow(false)
    val running = mutableRunning.asStateFlow()
    internal val mutableHistoryRevision = MutableStateFlow(0L)
    val historyRevision = mutableHistoryRevision.asStateFlow()
    internal val mutableHistoryError = MutableStateFlow(false)
    val historyError = mutableHistoryError.asStateFlow()
    companion object {
        @Volatile private var instance: MonitorRuntime? = null
        fun get(context: Context): MonitorRuntime = instance ?: synchronized(this) {
            instance ?: MonitorRuntime(context.applicationContext).also { instance = it }
        }
    }
}
