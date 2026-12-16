import XCTest
@testable import IPMonitor

final class IPMonitorTests: XCTestCase {
    func testCloudflareTrace() {
        let result = PublicIPParser.cloudflare("fl=123\nip=203.0.113.8\nloc=TW\ntls=TLSv1.3\n")
        XCTAssertEqual(result?.ip, "203.0.113.8")
        XCTAssertEqual(result?.countryCode, "TW")
        XCTAssertNil(PublicIPParser.cloudflare("loc=TW"))
        XCTAssertEqual(PublicIPParser.cloudflare("ip=203.0.113.8")?.ip, "203.0.113.8")
        XCTAssertNil(PublicIPParser.cloudflare(""))
        XCTAssertNil(PublicIPParser.cloudflare("ip=invalid\nloc=TW"))
        XCTAssertEqual(PublicIPParser.cloudflare("ip=2001:db8::1\nloc=TW")?.ip, "2001:db8::1")
    }
    func testIPWho() {
        let data = Data(#"{"success":true,"ip":"203.0.113.8","country":"Taiwan","country_code":"TW","connection":{"isp":"ISP A","org":"Org A"}}"#.utf8)
        XCTAssertEqual(PublicIPParser.ipWho(data), PublicIPResult(ip: "203.0.113.8", countryCode: "TW", country: "Taiwan", isp: "ISP A"))
        XCTAssertNil(PublicIPParser.ipWho(Data(#"{"success":false,"message":"limit"}"#.utf8)))
        XCTAssertNil(PublicIPParser.ipWho(Data("invalid".utf8)))
        let fallback = Data(#"{"success":true,"ip":"203.0.113.9","connection":{"org":"Org B"}}"#.utf8)
        XCTAssertEqual(PublicIPParser.ipWho(fallback)?.isp, "Org B")
    }
    func testIPInfoAndIPify() {
        let data = Data(#"{"ip":"198.51.100.3","country":"US","org":"AS123 Example"}"#.utf8)
        XCTAssertEqual(PublicIPParser.ipInfo(data), PublicIPResult(ip: "198.51.100.3", countryCode: "US", country: "美國", isp: "Example"))
        let taiwan = Data(#"{"ip":"203.0.113.8","city":"Taipei","country":"TW","org":"AS3462 Data Communication Business Group"}"#.utf8)
        XCTAssertEqual(PublicIPParser.ipInfo(taiwan),
                       PublicIPResult(ip: "203.0.113.8", countryCode: "TW", country: "台灣", isp: "Data Communication Business Group"))
        let unknown = Data(#"{"ip":"203.0.113.9","country":"XX","org":""}"#.utf8)
        XCTAssertEqual(PublicIPParser.ipInfo(unknown), PublicIPResult(ip: "203.0.113.9", countryCode: "XX", country: nil, isp: nil))
        let bare = Data(#"{"ip":"203.0.113.10"}"#.utf8)
        XCTAssertEqual(PublicIPParser.ipInfo(bare), PublicIPResult(ip: "203.0.113.10"))
        XCTAssertNil(PublicIPParser.ipInfo(Data(#"{"ip":"not-an-ip","country":"TW"}"#.utf8)))
        XCTAssertNil(PublicIPParser.ipInfo(Data("invalid".utf8)))
        XCTAssertNil(PublicIPParser.ipInfo(Data("{}".utf8)))
        XCTAssertEqual(PublicIPParser.ipify(" 198.51.100.3\n")?.ip, "198.51.100.3")
        XCTAssertNil(PublicIPParser.ipify("<html>Error</html>"))
    }
    func testISPNameStripsASNumber() {
        XCTAssertEqual(PublicIPParser.ispName(fromOrg: "AS3462 Data Communication Business Group"), "Data Communication Business Group")
        XCTAssertEqual(PublicIPParser.ispName(fromOrg: "  AS9924   Taiwan Fixed Network  "), "Taiwan Fixed Network")
        XCTAssertEqual(PublicIPParser.ispName(fromOrg: "ASUS Cloud"), "ASUS Cloud")
        XCTAssertEqual(PublicIPParser.ispName(fromOrg: "AS3462"), "AS3462")
        XCTAssertEqual(PublicIPParser.ispName(fromOrg: "Chunghwa Telecom"), "Chunghwa Telecom")
        XCTAssertNil(PublicIPParser.ispName(fromOrg: ""))
        XCTAssertNil(PublicIPParser.ispName(fromOrg: "  \n"))
        XCTAssertNil(PublicIPParser.ispName(fromOrg: nil))
    }
    func testCountryNameFromCode() {
        XCTAssertEqual(PublicIPParser.countryName(forCode: "TW"), "台灣")
        XCTAssertEqual(PublicIPParser.countryName(forCode: "JP"), "日本")
        XCTAssertNil(PublicIPParser.countryName(forCode: "XX"))
        XCTAssertNil(PublicIPParser.countryName(forCode: ""))
        XCTAssertNil(PublicIPParser.countryName(forCode: nil))
    }
    func testChangeDetector() {
        var detector = IPChangeDetector()
        XCTAssertNil(detector.observe(nil))
        XCTAssertNil(detector.observe(""))
        XCTAssertNil(detector.observe("203.0.113.1"))
        XCTAssertNil(detector.observe("203.0.113.1"))
        XCTAssertNil(detector.observe(nil))
        XCTAssertNil(detector.observe(" \n"))
        XCTAssertEqual(detector.observe("203.0.113.2"), IPChange(oldIP: "203.0.113.1", newIP: "203.0.113.2"))
        XCTAssertNil(detector.observe("203.0.113.2"))
    }
    func testHistoryLimit() {
        let entries = (0..<65).map { index in
            IPHistoryEntry(time: Date(timeIntervalSince1970: Double(index)), oldIP: "old", newIP: "\(index)",
                           country: nil, isp: nil, connType: .wifi, vpnActive: false)
        }
        let limited = IPHistoryStore.limited(entries)
        XCTAssertEqual(limited.count, 50)
        XCTAssertEqual(limited.first?.newIP, "15")
        XCTAssertEqual(limited.last?.newIP, "64")
        XCTAssertEqual(IPHistoryStore.limited([]), [])
        XCTAssertEqual(IPHistoryStore.limited(Array(entries.prefix(3))).count, 3)
    }
    private func syntheticDirectory() throws -> URL {
        #if os(macOS)
        let path = try XCTUnwrap(ProcessInfo.processInfo.environment["TMPDIR"])
        let root = URL(fileURLWithPath: path, isDirectory: true)
        #else
        let root = FileManager.default.temporaryDirectory
        #endif
        return root.appendingPathComponent(UUID().uuidString, isDirectory: true)
    }
    func testFallbackAndCancellation() {
        let done = expectation(description: "合成回應")
        Task {
            var calls: [String] = []
            let client = PublicIPClient { endpoint in
                calls.append(endpoint)
                switch endpoint {
                case "https://api.ipify.org": return Data("192.0.2.1".utf8)
                case "https://ipinfo.io/json": return Data(#"{"ip":"192.0.2.2","org":"Wrong"}"#.utf8)
                case "https://ipwho.is/": return Data(#"{"success":true,"ip":"192.0.2.1","connection":{"isp":"Example"}}"#.utf8)
                default: return nil
                }
            }
            let address = await client.address()
            XCTAssertEqual(address?.ip, "192.0.2.1")
            let geo = await client.metadata(expectedIP: "192.0.2.1")
            XCTAssertEqual(geo?.isp, "Example")
            XCTAssertEqual(calls.count, 4)
            let cancelled = PublicIPClient { endpoint in
                calls.append(endpoint)
                withUnsafeCurrentTask { $0?.cancel() }
                return nil
            }
            let stopped = await cancelled.address()
            XCTAssertNil(stopped)
            XCTAssertEqual(calls.count, 5)
            done.fulfill()
        }
        wait(for: [done], timeout: 5)
    }
    func testSessionConsent() {
        let settings = AppSettings(defaults: UserDefaults(suiteName: UUID().uuidString)!)
        XCTAssertFalse(settings.queryIP || settings.queryGeo || settings.probeLatency || settings.ipChangeAlert)
        settings.queryIP = true
        settings.queryGeo = true
        settings.ipChangeAlert = true
        settings.queryIP = false
        XCTAssertFalse(settings.queryGeo || settings.ipChangeAlert)
    }
    func testCorruptHistoryLocksUntilSuccessfulReload() throws {
        let directory = try syntheticDirectory()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appendingPathComponent("broken.json")
        let corrupt = Data("invalid".utf8)
        try corrupt.write(to: url)
        let store = IPHistoryStore(fileURL: url)
        let item = IPHistoryEntry(time: Date(), oldIP: "192.0.2.1", newIP: "192.0.2.2",
                                  country: nil, isp: nil, connType: .wifi, vpnActive: false)
        XCTAssertThrowsError(try store.read())
        XCTAssertThrowsError(try store.append(item, to: []))
        XCTAssertThrowsError(try store.clear())
        XCTAssertEqual(try Data(contentsOf: url), corrupt)
        try Data("[]".utf8).write(to: url)
        XCTAssertThrowsError(try store.append(item, to: []))
        XCTAssertTrue(try store.read().isEmpty)
        XCTAssertEqual(try store.append(item, to: []), [item])
        XCTAssertThrowsError(try store.append(item, to: []))
        XCTAssertEqual(try store.read(), [item])
    }
    func testResponseBoundaries() {
        XCTAssertNil(PublicIPParser.validIP("192.0.2.1\0suffix"))
        XCTAssertNil(PublicIPParser.validIP("192.0.2.1\t"))
        XCTAssertNil(PublicIPParser.cloudflare("ip=192.0.2.1\nloc=ABC")?.countryCode)
        XCTAssertNil(PublicIPParser.ipInfo(Data(#"{"ip":"192.0.2.1","org":"X\u0000Y"}"#.utf8))?.isp)
        XCTAssertNil(PublicIPParser.ispName(fromOrg: "A\u{202e}B"))
        XCTAssertNil(PublicIPParser.ispName(fromOrg: String(repeating: "a", count: 257)))
        var data = Data(count: 65_535)
        XCTAssertFalse(PublicIPClient.append(0, to: &data))
        XCTAssertTrue(PublicIPClient.append(65, to: &data))
        XCTAssertFalse(PublicIPClient.append(66, to: &data))
    }
    func testHistoryPersistence() throws {
        // 測試資料只放在測試容器的暫存目錄，不碰 App 的正式紀錄。
        let directory = try syntheticDirectory()
        let store = IPHistoryStore(fileURL: directory.appendingPathComponent("history.json"))
        XCTAssertTrue(try store.read().isEmpty)
        let entry = IPHistoryEntry(time: Date(), oldIP: "a", newIP: "b", country: "TW", isp: "ISP", connType: .cellular, vpnActive: true)
        _ = try store.append(entry, to: [])
        XCTAssertEqual(try store.read(), [entry])
        try store.clear()
        XCTAssertTrue(try store.read().isEmpty)
    }
    func testThreeFailuresAndRecovery() {
        var tracker = FailureTracker()
        XCTAssertTrue(tracker.observe(success: false))
        XCTAssertTrue(tracker.observe(success: false))
        XCTAssertFalse(tracker.observe(success: false))
        XCTAssertFalse(tracker.observe(success: false))
        XCTAssertTrue(tracker.observe(success: true))
        XCTAssertEqual(tracker.consecutiveFailures, 0)
    }
    func testDefaultSettingsAndPersistence() {
        let defaults = UserDefaults(suiteName: "IPMonitorTests.\(UUID().uuidString)")!
        let settings = AppSettings(defaults: defaults)
        XCTAssertEqual(settings.ipPollSeconds, 30)
        XCTAssertEqual(settings.latencyPollSeconds, 5)
        settings.showPublicIP = false
        settings.ipPollSeconds = 120
        let restored = AppSettings(defaults: defaults)
        XCTAssertFalse(restored.showPublicIP)
        XCTAssertEqual(restored.ipPollSeconds, 120)
    }
    private func simpleLine(
        ip: String? = "198.51.100.42", latency: String? = "6 ms", none: Bool = false,
        conn: Bool = true, showIP: Bool = true, showLatency: Bool = true
    ) -> String {
        DisplayContent.simpleLine(connTitle: none ? "無網路" : "Wi-Fi", ip: ip, latency: latency,
                                  connIsNone: none, showConn: conn, showIP: showIP, showLatency: showLatency)
    }
    func testSimpleLineWithAllFields() {
        XCTAssertEqual(simpleLine(), "Wi-Fi · 198.51.100.42 · 6 ms")
    }
    func testSimpleLineUsesIPPlaceholder() {
        for ip in [nil, "", "  "] as [String?] {
            XCTAssertEqual(simpleLine(ip: ip), "Wi-Fi · 查詢中… · 6 ms")
        }
    }
    func testSimpleLineUsesLatencyPlaceholder() {
        XCTAssertEqual(simpleLine(latency: nil), "Wi-Fi · 198.51.100.42 · -- ms")
        XCTAssertEqual(simpleLine(ip: nil, latency: nil), "Wi-Fi · 查詢中… · -- ms")
    }
    func testSimpleLineWithoutNetwork() {
        XCTAssertEqual(simpleLine(none: true), "無網路")
        XCTAssertEqual(simpleLine(none: true, conn: false), "無網路")
    }
    func testSimpleLineAllOffTakesPriority() {
        for none in [false, true] {
            XCTAssertEqual(simpleLine(none: none, conn: false, showIP: false, showLatency: false), "所有顯示功能已關閉")
        }
    }
    func testSimpleLinePartialFieldsKeepOrder() {
        XCTAssertEqual(simpleLine(showIP: false), "Wi-Fi · 6 ms")
        XCTAssertEqual(simpleLine(conn: false), "198.51.100.42 · 6 ms")
        XCTAssertEqual(simpleLine(showLatency: false), "Wi-Fi · 198.51.100.42")
        XCTAssertEqual(simpleLine(showIP: false, showLatency: false), "Wi-Fi")
        XCTAssertEqual(simpleLine(conn: false, showLatency: false), "198.51.100.42")
        XCTAssertEqual(simpleLine(conn: false, showIP: false), "6 ms")
    }
    func testOverlayStyleDefaultsAndPersistence() {
        let suite = "IPMonitorTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        let settings = AppSettings(defaults: defaults)
        XCTAssertEqual(settings.overlayStyle, .simple)
        settings.overlayStyle = .full
        XCTAssertEqual(defaults.string(forKey: "overlayStyle"), "full")
        XCTAssertEqual(AppSettings(defaults: defaults).overlayStyle, .full)
        settings.overlayStyle = .simple
        XCTAssertEqual(AppSettings(defaults: defaults).overlayStyle, .simple)
    }
    func testInvalidOverlayStyleDefaultsToSimple() {
        let suite = "IPMonitorTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defaults.set("invalid", forKey: "overlayStyle")
        XCTAssertEqual(AppSettings(defaults: defaults).overlayStyle, .simple)
    }
}
