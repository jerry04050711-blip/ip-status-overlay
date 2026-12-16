package io.github.ipmonitor

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class MonitorLogicTest {
    private val temporary by lazy { Files.createTempDirectory("ip-monitor-").toFile() }

    @Test fun consentDoesNotFollowDisplayOrAlert() {
        val defaults = MonitorSettings()
        assertFalse(defaults.queryIp || defaults.queryGeo || defaults.probeLatency || defaults.ipChangeAlert)
        assertEquals(defaults, defaults.consent("ipChangeAlert", true).consent("queryGeo", true))
        val enabled = defaults.consent("queryIp", true).consent("queryGeo", true).consent("ipChangeAlert", true)
        assertTrue(enabled.copy(showPublicIp = false).queryIp)
        val stopped = enabled.consent("queryIp", false)
        assertFalse(stopped.queryIp || stopped.queryGeo || stopped.ipChangeAlert)
        assertNotEquals(enabled.epoch, stopped.consent("queryIp", true).epoch)
    }
    @Test fun cancelledRequestCannotFallBackOrPublish() {
        var active = true
        var calls = 0
        val client = PublicIpClient {
            calls++
            active = false
            "ip=192.0.2.1"
        }
        assertNull(client.query(null, true) { active })
        assertNull(client.query(null, true) { active })
        assertEquals(1, calls)
    }
    @Test fun changedPathDuringMetadataRejectsResponse() {
        var revision = 1
        val calls = mutableListOf<String>()
        val client = PublicIpClient {
            calls += it
            if (it.endsWith("trace")) "ip=192.0.2.1" else {
                revision++
                """{"ip":"192.0.2.1","country":"TW"}"""
            }
        }
        assertNull(client.query(null, true) { revision == 1 })
        assertEquals(2, calls.size)
    }
    @Test fun rejectsControlAndOversize() {
        assertNull(IpParsers.validIp("192.0.2.1\u0000suffix"))
        assertNull(IpParsers.trace("ip=192.0.2.1\t"))
        assertNull(IpParsers.ispName("A\u202eB"))
        assertNull(IpParsers.ispName("a".repeat(257)))
        assertNull(IpParsers.ipInfo("""{"ip":"192.0.2.1","org":"X\u0000Y"}""")?.isp)
        assertNull(readBounded("X\u0000Y".byteInputStream()) { true })
        assertNull(readBounded("a".byteInputStream()) { false })
        val multibyte = "界".repeat(21845)
        assertEquals(multibyte + "a", readBounded((multibyte + "a").byteInputStream()) { true })
        assertNull(readBounded((multibyte + "ab").byteInputStream()) { true })
    }
    @Test fun firstIpIsNotAChange() {
        assertFalse(IpChangeDetector.changed(null, "1.1.1.1"))
        assertFalse(IpChangeDetector.changed("", "1.1.1.1"))
    }
    @Test fun failureDoesNotCountAsAChange() {
        assertFalse(IpChangeDetector.changed("1.1.1.1", null))
        assertFalse(IpChangeDetector.changed("1.1.1.1", "  "))
    }
    @Test fun comparesLastValidIp() {
        assertFalse(IpChangeDetector.changed("1.1.1.1", " 1.1.1.1 "))
        assertTrue(IpChangeDetector.changed("1.1.1.1", "8.8.8.8"))
    }
    @Test fun threeFailedRoundsAreRequired() {
        val tracker = OnlineTracker()
        assertTrue(tracker.record(null))
        assertTrue(tracker.record(null))
        assertFalse(tracker.record(null))
        assertFalse(tracker.record(null))
        assertTrue(tracker.record(12))
        assertTrue(tracker.record(null))
    }
    @Test fun networkChangeCanResetFailures() {
        val tracker = OnlineTracker()
        repeat(3) { tracker.record(null) }
        tracker.reset()
        assertTrue(tracker.record(null))
    }
    @Test fun parsesCloudflareTrace() {
        val value = IpParsers.trace("fl=abc\nip=203.0.113.9\nloc=tw\ntls=TLSv1.3\n")!!
        assertEquals("203.0.113.9", value.ip)
        assertEquals("TW", value.countryCode)
    }
    @Test fun parsesCrLfAndIpv6Trace() {
        val value = IpParsers.trace("ip=2001:db8::1\r\nloc=JP\r\n")!!
        assertEquals("2001:db8::1", value.ip)
        assertEquals("JP", value.countryCode)
    }
    @Test fun rejectsInvalidAddressesAndHtml() {
        listOf("", "999.2.3.4", "1.2.3", "01.2.3.4", "<html>1.1.1.1</html>",
            "host.example", "::::", "2001:db8", "1:2:3:4:5:6:7:8::", "::ffff:999.1.1.1")
            .forEach { assertNull(it, IpParsers.validIp(it)) }
        assertNull(IpParsers.trace("loc=TW"))
    }
    @Test fun acceptsFullAndCompressedIpv6() {
        listOf("::1", "::", "2001:db8::8", "1:2:3:4:5:6:7:8", "::ffff:192.0.2.1")
            .forEach { assertEquals(it, IpParsers.validIp(it)) }
    }
    @Test fun ipifyTrimsNewline() {
        assertEquals("1.1.1.1", IpParsers.plain("1.1.1.1\n")!!.ip)
    }
    @Test fun ipWhoReadsIspAndCountry() {
        val value = IpParsers.ipWho("""{"success":true,"ip":"1.1.1.1","country":"Australia","country_code":"AU","connection":{"isp":"Cloudflare","org":"Other"}}""")!!
        assertEquals("Australia", value.country)
        assertEquals("AU", value.countryCode)
        assertEquals("Cloudflare", value.isp)
    }
    @Test fun ipWhoFallsBackToOrg() {
        assertEquals("Example", IpParsers.ipWho("""{"success":true,"ip":"1.1.1.1","connection":{"org":"Example"}}""")!!.isp)
    }
    @Test fun jsonFailuresDoNotEscape() {
        assertNull(IpParsers.ipWho("bad json"))
        assertNull(IpParsers.ipInfo("[]"))
        assertNull(IpParsers.ipWho("""{"success":false,"ip":"1.1.1.1"}"""))
        assertNull(IpParsers.ipInfo("""{"ip":"not an IP"}"""))
    }
    @Test fun ipInfoCountryIsACode() {
        val value = IpParsers.ipInfo("""{"ip":"8.8.8.8","country":"US","org":"AS15169 Google LLC"}""")!!
        assertEquals("US", value.countryCode)
        assertEquals("美國", value.country)
        assertEquals("Google LLC", value.isp)
    }
    @Test fun ipInfoUnknownCountryKeepsOnlyCode() {
        val value = IpParsers.ipInfo("""{"ip":"8.8.8.8","country":"XQ"}""")!!
        assertEquals("XQ", value.countryCode)
        assertNull(value.country)
        assertNull(value.isp)
    }
    @Test fun ispNameStripsAsNumber() {
        assertEquals("Data Communication Business Group",
            IpParsers.ispName("AS3462 Data Communication Business Group"))
        assertEquals("Google LLC", IpParsers.ispName("  as15169   Google LLC "))
        assertEquals("Chunghwa Telecom", IpParsers.ispName("Chunghwa Telecom"))
        assertEquals("ASUS Cloud", IpParsers.ispName("ASUS Cloud"))
        assertEquals("AS3462", IpParsers.ispName("AS3462"))
        assertNull(IpParsers.ispName(""))
        assertNull(IpParsers.ispName("   "))
        assertNull(IpParsers.ispName(null))
    }
    @Test fun countryNameFromCode() {
        assertEquals("台灣", IpParsers.countryName("TW"))
        assertEquals("日本", IpParsers.countryName("jp"))
        assertNull(IpParsers.countryName("XQ"))
        assertNull(IpParsers.countryName("USA"))
        assertNull(IpParsers.countryName(""))
        assertNull(IpParsers.countryName(null))
    }
    @Test fun primaryFailuresUseBothFallbacks() {
        val calls = mutableListOf<String>()
        val client = PublicIpClient { url ->
            calls += url
            when (url) {
                "https://api.ipify.org" -> "1.1.1.1"
                "https://ipwho.is/" -> """{"success":true,"ip":"1.1.1.1","country":"Australia","country_code":"AU","connection":{"isp":"Cloudflare"}}"""
                else -> throw java.io.IOException("測試錯誤")
            }
        }
        assertEquals("Cloudflare", client.query(null, true)!!.isp)
        assertEquals(listOf("https://1.1.1.1/cdn-cgi/trace", "https://api.ipify.org",
            "https://ipinfo.io/json", "https://ipwho.is/"), calls)
    }
    @Test fun primaryEndpointsAreIpv4TraceAndIpinfo() {
        val calls = mutableListOf<String>()
        val result = PublicIpClient { url ->
            calls += url
            when (url) {
                "https://1.1.1.1/cdn-cgi/trace" -> "ip=203.0.113.9\nloc=TW\n"
                "https://ipinfo.io/json" -> """{"ip":"203.0.113.9","country":"TW","org":"AS3462 Data Communication Business Group"}"""
                else -> throw java.io.IOException("不應呼叫 $url")
            }
        }.query(null, true)!!
        assertEquals(listOf("https://1.1.1.1/cdn-cgi/trace", "https://ipinfo.io/json"), calls)
        assertFalse(calls.any { "www.cloudflare.com" in it })
        assertEquals(IpDetails("203.0.113.9", "TW", "台灣", "Data Communication Business Group"), result)
    }
    @Test fun sameIpWithMetadataDoesNotQueryGeoAgain() {
        val calls = mutableListOf<String>()
        val previous = IpDetails("1.1.1.1", "AU", "Australia", "Cloudflare")
        val result = PublicIpClient { url -> calls += url; "ip=1.1.1.1\nloc=AU" }.query(previous, true)
        assertEquals(previous, result)
        assertEquals(1, calls.size)
    }
    @Test fun missingIspRetriesMetadata() {
        val calls = mutableListOf<String>()
        val result = PublicIpClient { url ->
            calls += url
            if (url.endsWith("trace")) "ip=1.1.1.1\nloc=AU" else
                """{"ip":"1.1.1.1","country":"AU","org":"AS13335 Example"}"""
        }.query(IpDetails("1.1.1.1", "AU"), true)
        assertEquals("Example", result!!.isp)
        assertEquals(listOf("https://1.1.1.1/cdn-cgi/trace", "https://ipinfo.io/json"), calls)
    }
    @Test fun differentIpNeverReusesOldMetadata() {
        val previous = IpDetails("1.1.1.1", "AU", "Australia", "Old ISP")
        val result = PublicIpClient { url ->
            if (url.endsWith("trace")) "ip=8.8.8.8\nloc=US" else null
        }.query(previous, true)!!
        assertEquals("8.8.8.8", result.ip)
        assertEquals("US", result.countryCode)
        assertNull(result.isp)
        assertNull(result.country)
    }
    @Test fun metadataForDifferentIpIsRejectedAndFallbackTried() {
        val calls = mutableListOf<String>()
        val result = PublicIpClient { url ->
            calls += url
            when {
                url.endsWith("trace") -> "ip=1.1.1.1\nloc=AU"
                url == "https://ipinfo.io/json" -> """{"ip":"8.8.8.8","org":"AS1 Wrong"}"""
                else -> """{"success":true,"ip":"1.1.1.1","connection":{"isp":"Correct"}}"""
            }
        }.query(null, true)!!
        assertEquals("Correct", result.isp)
        assertEquals(listOf("https://1.1.1.1/cdn-cgi/trace", "https://ipinfo.io/json", "https://ipwho.is/"), calls)
    }
    @Test fun ipv6FromIpwhoIsRejectedWhenFirstStepIsIpv4() {
        val result = PublicIpClient { url ->
            when (url) {
                "https://1.1.1.1/cdn-cgi/trace" -> "ip=203.0.113.9\nloc=TW"
                "https://ipwho.is/" -> """{"success":true,"ip":"2001:db8::1","connection":{"isp":"Wrong"}}"""
                else -> null
            }
        }.query(null, true)!!
        assertEquals("203.0.113.9", result.ip)
        assertEquals("TW", result.countryCode)
        assertNull(result.isp)
    }
    @Test fun completeLookupFailureReturnsNull() {
        var calls = 0
        assertNull(PublicIpClient { calls++; throw IllegalStateException("失敗") }.query(null, true))
        assertEquals(2, calls)
    }
    @Test fun metadataCanBeSkipped() {
        var calls = 0
        val result = PublicIpClient { calls++; "ip=1.1.1.1\nloc=AU" }.query(null, false)
        assertEquals("1.1.1.1", result!!.ip)
        assertNull(result.countryCode)
        assertEquals(1, calls)
    }
    private fun entry(index: Int) = IpHistoryEntry(index.toLong(), "1.1.1.1", "8.8.8.8",
        if (index % 2 == 0) "臺灣" else null, "ISP \"測試\"", ConnType.WIFI, true)

    @Test fun historyRoundTripPreservesValues() {
        val entries = listOf(entry(1), entry(2))
        assertEquals(entries, HistoryCodec.decode(HistoryCodec.encode(entries)))
    }
    @Test fun historyRetainsLatestFifty() {
        val store = IpHistoryStore(java.io.File(temporary, "history.json"))
        assertTrue(store.read().getOrThrow().isEmpty())
        repeat(53) { assertTrue(store.append(entry(it)).isSuccess) }
        val saved = store.read().getOrThrow()
        assertEquals(50, saved.size)
        assertEquals(3L, saved.first().timeMillis)
        assertEquals(52L, saved.last().timeMillis)
        assertTrue(store.clear().isSuccess)
        assertTrue(store.read().getOrThrow().isEmpty())
    }
    @Test fun corruptHistoryIsPreservedUntilExplicitClear() {
        val file = java.io.File(temporary, "broken.json")
        file.writeText("not JSON")
        val store = IpHistoryStore(file)
        assertTrue(store.read().isFailure)
        assertTrue(store.append(entry(1)).isFailure)
        assertEquals("not JSON", file.readText())
        assertTrue(store.clear().isSuccess)
        assertEquals(emptyList<IpHistoryEntry>(), store.read().getOrThrow())
    }
    @Test fun compactShowsNoNetworkInsteadOfStaleIp() {
        val settings = MonitorSettings(queryIp = true)
        val disconnected = NetState(publicIp = "203.0.113.9")
        fun offlineLabel(id: Int): String {
            assertEquals(R.string.no_network, id)
            return "無網路"
        }

        assertEquals("無網路", StatusText.compact(disconnected, settings, ::offlineLabel))
        assertEquals("無網路", StatusText.compact(disconnected.copy(connType = ConnType.WIFI), settings, ::offlineLabel))
        assertEquals("無網路", StatusText.compact(disconnected.copy(publicIp = null), settings, ::offlineLabel))
    }

    @Test fun compactPreservesOnlineDisplay() {
        val connected = NetState(connType = ConnType.WIFI, publicIp = "203.0.113.9", online = true)
        val settings = MonitorSettings(queryIp = true)
        val labels = mapOf(R.string.waiting to "等待查詢", R.string.wifi to "Wi-Fi")

        assertEquals("203.0.113.9", StatusText.compact(connected, settings, labels::getValue))
        assertEquals("等待查詢", StatusText.compact(connected.copy(publicIp = null), settings, labels::getValue))
        assertEquals("Wi-Fi", StatusText.compact(connected, settings.copy(showPublicIp = false), labels::getValue))
    }

    private fun simpleLine(
        ip: String? = "198.51.100.42", latency: String? = "6 ms", none: Boolean = false,
        conn: Boolean = true, showIP: Boolean = true, showLatency: Boolean = true
    ) = SimpleLine.build(if (none) "無網路" else "Wi-Fi", ip, latency, none,
        conn, showIP, showLatency, "等待查詢", "所有顯示功能已關閉")

    @Test fun simpleLineWithAllFields() {
        assertEquals("Wi-Fi · 198.51.100.42 · 6 ms", simpleLine())
    }
    @Test fun simpleLineUsesIpPlaceholder() {
        for (ip in listOf(null, "", "  "))
            assertEquals("Wi-Fi · 等待查詢 · 6 ms", simpleLine(ip = ip))
    }
    @Test fun simpleLineUsesLatencyPlaceholder() {
        assertEquals("Wi-Fi · 198.51.100.42 · -- ms", simpleLine(latency = null))
        assertEquals("Wi-Fi · 等待查詢 · -- ms", simpleLine(ip = null, latency = null))
    }
    @Test fun simpleLineWithoutNetwork() {
        assertEquals("無網路", simpleLine(none = true))
        assertEquals("無網路", simpleLine(none = true, conn = false))
    }
    @Test fun simpleLineAllOffTakesPriority() {
        for (none in listOf(false, true))
            assertEquals("所有顯示功能已關閉", simpleLine(none = none, conn = false, showIP = false, showLatency = false))
    }
    @Test fun simpleLinePartialFieldsKeepOrder() {
        assertEquals("Wi-Fi · 6 ms", simpleLine(showIP = false))
        assertEquals("198.51.100.42 · 6 ms", simpleLine(conn = false))
        assertEquals("Wi-Fi · 198.51.100.42", simpleLine(showLatency = false))
        assertEquals("Wi-Fi", simpleLine(showIP = false, showLatency = false))
        assertEquals("198.51.100.42", simpleLine(conn = false, showLatency = false))
        assertEquals("6 ms", simpleLine(conn = false, showIP = false))
    }
    @Test fun defaultOverlayStyleIsSimple() {
        assertEquals(OverlayStyle.SIMPLE, MonitorSettings().overlayStyle)
    }
}
