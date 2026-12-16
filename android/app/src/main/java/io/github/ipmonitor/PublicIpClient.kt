package io.github.ipmonitor

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

object IpParsers {
    // 不用 InetAddress，避免解析測試或驗證字串時觸發 DNS。
    fun validIp(raw: String?): String? {
        if (raw == null || raw.length > 64 || raw.any { it.code !in 32..126 }) return null
        val s = raw.trim().takeIf { it.isNotEmpty() } ?: return null
        if (':' in s) {
            if (s.count { it == ':' } !in 2..7 || s.any { it !in "0123456789abcdefABCDEF:." }) return null
            if (s.windowed(2).count { it == "::" } > 1 || ":::" in s) return null
            val compressed = "::" in s
            if ((s.startsWith(':') && !s.startsWith("::")) || (s.endsWith(':') && !s.endsWith("::"))) return null
            val parts = s.split(':').filter { it.isNotEmpty() }
            var units = 0
            for ((index, part) in parts.withIndex()) {
                if ('.' in part) {
                    if (index != parts.lastIndex || !s.endsWith(part) || validV4(part) == null) return null
                    units += 2
                } else {
                    if (part.length !in 1..4) return null
                    units++
                }
            }
            return s.takeIf { if (compressed) units < 8 else units == 8 }
        }
        return validV4(s)
    }
    private fun validV4(s: String): String? {
        val parts = s.split('.')
        return s.takeIf {
            parts.size == 4 && parts.all { p ->
                p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } &&
                    p.toIntOrNull()?.let { it in 0..255 } == true && (p.length == 1 || !p.startsWith('0'))
            }
        }
    }
    private fun clean(s: String?): String? = s?.takeIf { value ->
        value.toByteArray().size <= 256 && value.none { it.isISOControl() || it.category in
            setOf(CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR) }
    }?.trim()?.takeUnless { it.isEmpty() || it == "null" }
    private fun code(s: String?): String? = clean(s)?.uppercase()?.takeIf {
        it.length == 2 && it.all { c -> c in 'A'..'Z' }
    }
    fun trace(body: String): IpDetails? {
        if ('\u0000' in body) return null
        val values = body.lineSequence().mapNotNull { line ->
            val pos = line.indexOf('=')
            if (pos < 0) null else line.substring(0, pos).trim() to line.substring(pos + 1)
        }.toMap()
        return validIp(values["ip"])?.let { IpDetails(it, code(values["loc"])) }
    }
    fun plain(body: String): IpDetails? = validIp(body.trim('\r', '\n'))?.let { IpDetails(it) }
    fun ipWho(body: String): IpDetails? = runCatching {
        val j = JSONObject(body)
        if (!j.optBoolean("success", false)) return@runCatching null
        val ip = validIp(j.optString("ip")) ?: return@runCatching null
        val conn = j.optJSONObject("connection")
        IpDetails(ip, code(j.optString("country_code")), clean(j.optString("country")),
            clean(conn?.optString("isp")) ?: clean(conn?.optString("org")))
    }.getOrNull()
    fun ipInfo(body: String): IpDetails? = runCatching {
        val j = JSONObject(body)
        val ip = validIp(j.optString("ip")) ?: return@runCatching null
        val cc = code(j.optString("country"))
        IpDetails(ip, cc, countryName(cc), ispName(j.optString("org")))
    }.getOrNull()
    // ipinfo 的 org 形如 "AS3462 Data Communication Business Group"；去掉開頭 AS 編號。
    // 只有 AS 編號時保留原字串，空值回傳 null。
    fun ispName(org: String?): String? {
        val s = clean(org) ?: return null
        return Regex("^AS\\d+\\s+(.+)$", RegexOption.IGNORE_CASE).find(s)?.groupValues?.get(1)?.trim() ?: s
    }
    // 由兩碼國碼推得繁中國名；推不出（未知代碼會原樣回傳）時回傳 null，只顯示國碼。
    fun countryName(countryCode: String?): String? {
        val cc = code(countryCode) ?: return null
        val name = runCatching { Locale("", cc).getDisplayCountry(Locale.TRADITIONAL_CHINESE) }.getOrNull()
        return name?.trim()?.takeUnless { it.isEmpty() || it.equals(cc, ignoreCase = true) }
    }
}

class PublicIpClient(private val get: ((String) -> String?)? = null) {
    private val pending = java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>()
    fun cancel() { runCatching { pending.getAndSet(null)?.disconnect() } }
    fun query(previous: IpDetails?, includeMetadata: Boolean,
        shouldContinue: () -> Boolean = { true }): IpDetails? {
        fun fetch(url: String, parse: (String) -> IpDetails?): IpDetails? =
            if (!shouldContinue()) null else runCatching {
                val body = if (get != null) get.invoke(url) else httpGet(url, shouldContinue)
                body?.let(parse)?.takeIf { shouldContinue() }
            }.getOrNull()
        val current = fetch("https://1.1.1.1/cdn-cgi/trace", IpParsers::trace)
            ?: fetch("https://api.ipify.org", IpParsers::plain) ?: return null
        if (!includeMetadata) return IpDetails(current.ip)
        if (previous != null && current.ip == previous.ip && previous.countryCode != null && previous.isp != null) {
            return previous.copy(countryCode = current.countryCode ?: previous.countryCode)
        }
        // 端點不可帶 IP 參數；跨請求網路可能切換，僅合併相同 IP 的資訊。
        val details = fetch("https://ipinfo.io/json", IpParsers::ipInfo)?.takeIf { it.ip == current.ip }
            ?: fetch("https://ipwho.is/", IpParsers::ipWho)?.takeIf { it.ip == current.ip }
        if (!shouldContinue()) return null
        return current.copy(
            countryCode = details?.countryCode ?: current.countryCode,
            country = details?.country, isp = details?.isp
        )
    }
    private fun httpGet(url: String, active: () -> Boolean): String? {
        if (!active()) return null
        val connection = URL(url).openConnection() as HttpURLConnection
        pending.set(connection)
        return try {
            if (!active()) return null
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            if (connection.responseCode !in 200..299 || !active() || connection.contentLengthLong > 65_536) null
            else connection.inputStream.use { readBounded(it, active) }
        } finally {
            pending.compareAndSet(connection, null)
            connection.disconnect()
        }
    }
}

internal fun readBounded(reader: java.io.InputStream, active: () -> Boolean): String? {
    val buffer = ByteArray(65_537)
    var count = 0
    while (count < buffer.size) {
        if (!active()) return null
        val n = reader.read(buffer, count, buffer.size - count)
        if (n < 0) break
        count += n
    }
    if (count > 65_536 || !active() || buffer.indexOf(0) in 0 until count) return null
    return buffer.decodeToString(0, count, throwOnInvalidSequence = true)
}
