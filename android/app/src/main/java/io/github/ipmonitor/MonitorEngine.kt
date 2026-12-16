package io.github.ipmonitor

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MonitorEngine(
    context: Context,
    private val runtime: MonitorRuntime,
    private val onIpChanged: () -> Unit
) {
    private val network = NetworkMonitor(context)
    private val client = PublicIpClient()
    private val probe = LatencyProbe()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ipMutex = Mutex()
    private val tracker = OnlineTracker()
    private var started = false
    private var previous: IpDetails? = null

    @Volatile private var generation = 0L
    private fun invalidate() {
        generation++
        client.cancel()
        probe.cancel()
        previous = null
        tracker.reset()
        runtime.mutableState.value = NetState()
    }
    private var baseline: String? = null
    fun start() {
        if (started) return
        network.onPathChange = { invalidate() }
        network.start()
        runtime.stopMonitoring = ::stop
        runtime.prefs.onConsentChange = {
            invalidate()
            baseline = null
            val path = network.connection.value
            runtime.mutableState.value = NetState(connType = path.connType, vpnActive = path.vpnActive,
                localIp = path.localIp, online = path.available)
        }
        started = true
        scope.launch {
            network.revision.collect {
                val conn = network.connection.value
                runtime.mutableState.update { old -> old.copy(
                    connType = conn.connType, vpnActive = conn.vpnActive, localIp = conn.localIp,
                    online = conn.available, latencyMs = null,
                    lastUpdatedMillis = System.currentTimeMillis()
                ) }
            }
        }
        scope.launch {
            runtime.prefs.settings.map { Triple(it.queryIp, it.ipPollSeconds, it.epoch) }
                .distinctUntilChanged().collectLatest { (enabled, interval) ->
                    if (enabled) while (true) {
                        queryIp()
                        delay(interval * 1_000L)
                    }
                }
        }
        scope.launch {
            network.revision.drop(1).collectLatest {
                delay(1_500)
                queryIp()
            }
        }
        scope.launch {
            runtime.prefs.settings.map { Triple(it.probeLatency, it.latencyPollSeconds, it.epoch) }
                .distinctUntilChanged().collectLatest { (enabled, interval) ->
                    tracker.reset()
                    if (!enabled) {
                        runtime.mutableState.update { it.copy(latencyMs = null,
                            online = connAvailable(network.connection.value)) }
                    } else {
                        var lastRevision = -1L
                        while (true) {
                            val revision = network.revision.value
                            if (revision != lastRevision) {
                                tracker.reset()
                                lastRevision = revision
                            }
                            val hasNetwork = connAvailable(network.connection.value)
                            val context = currentCoroutineContext()
                            val token = generation
                            fun active() = context.isActive && token == generation &&
                                runtime.prefs.settings.value.probeLatency && revision == network.revision.value
                            val latency = if (hasNetwork) withContext(Dispatchers.IO) {
                                probe.measure(::active)
                            } else null
                            currentCoroutineContext().ensureActive()
                            if (active()) {
                                val online = tracker.record(latency) && hasNetwork
                                runtime.mutableState.update { it.copy(latencyMs = latency, online = online,
                                    lastUpdatedMillis = System.currentTimeMillis()) }
                            } else tracker.reset()
                            delay(interval * 1_000L)
                        }
                    }
                }
        }
    }
    private fun connAvailable(conn: ConnectionSnapshot) = conn.connType != ConnType.NONE
    private suspend fun queryIp() = ipMutex.withLock {
        val settings = runtime.prefs.settings.value
        if (!settings.queryIp || !connAvailable(network.connection.value)) return@withLock
        val revision = network.revision.value
        val context = currentCoroutineContext()
        val token = generation
        val cached = previous
        fun active() = context.isActive && token == generation && revision == network.revision.value &&
            runtime.prefs.settings.value.queryIp && runtime.prefs.settings.value.epoch == settings.epoch
        val result = withContext(Dispatchers.IO) {
            client.query(cached, includeMetadata = settings.queryGeo, shouldContinue = ::active)
        }
        currentCoroutineContext().ensureActive()
        if (!active()) return@withLock
        if (result == null) {
            previous = null
            runtime.mutableState.update { it.copy(publicIp = null, ipCheckedAtMillis = null, countryCode = null, country = null, isp = null) }
            return@withLock
        }
        val now = System.currentTimeMillis()
        val oldIp = baseline
        baseline = result.ip
        val changed = IpChangeDetector.changed(oldIp, result.ip) && runtime.prefs.settings.value.ipChangeAlert
        previous = result
        runtime.mutableState.update { it.copy(
            publicIp = result.ip, ipCheckedAtMillis = now, countryCode = result.countryCode, country = result.country, isp = result.isp,
            lastIpChangeAtMillis = if (changed) now else it.lastIpChangeAtMillis,
            lastUpdatedMillis = now
        ) }
        if (changed && oldIp != null) {
            val state = runtime.state.value
            val entry = IpHistoryEntry(now, oldIp, result.ip, result.country ?: result.countryCode,
                result.isp, state.connType, state.vpnActive)
            val saved = withContext(Dispatchers.IO) {
                if (active()) runtime.history.append(entry) else null
            } ?: return@withLock
            if (!active()) return@withLock
            runtime.mutableHistoryError.value = saved.isFailure
            runtime.mutableHistoryRevision.value += 1
            currentCoroutineContext().ensureActive()
            onIpChanged()
        }
    }
    fun stop() {
        if (!started) return
        runtime.prefs.onConsentChange = null
        runtime.stopMonitoring = null
        scope.cancel()
        invalidate()
        baseline = null
        if (started) network.stop()
        started = false
    }
}
