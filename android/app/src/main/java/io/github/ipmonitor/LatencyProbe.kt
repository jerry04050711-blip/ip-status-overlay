package io.github.ipmonitor

import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

class LatencyProbe {
    private val pending = java.util.concurrent.atomic.AtomicReference<Socket?>()
    fun cancel() { runCatching { pending.getAndSet(null)?.close() } }
    fun measure(shouldContinue: () -> Boolean = { true }): Int? {
        for (host in listOf("1.1.1.1", "8.8.8.8")) {
            if (!shouldContinue()) return null
            try {
                Socket().use { socket ->
                    pending.set(socket)
                    if (!shouldContinue()) return null
                    val start = System.nanoTime()
                    socket.connect(InetSocketAddress(host, 443), 2_000)
                    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                        .coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                }
            } catch (_: Exception) { /* 繼續嘗試備援目標。 */ }
            finally { pending.set(null) }
        }
        return null
    }
}
