import Foundation
import Darwin

struct PublicIPResult: Equatable {
    let ip: String
    var countryCode: String?
    var country: String?
    var isp: String?
}

enum PublicIPParser {
    static func validIP(_ string: String) -> String? {
        guard string.utf8.count <= 64, string.utf8.allSatisfy({ (32...126).contains($0) }) else { return nil }
        let value = string.trimmingCharacters(in: .whitespaces)
        var ipv4 = in_addr()
        var ipv6 = in6_addr()
        guard value.withCString({ inet_pton(AF_INET, $0, &ipv4) }) == 1 ||
                value.withCString({ inet_pton(AF_INET6, $0, &ipv6) }) == 1 else { return nil }
        return value
    }
    static func cloudflare(_ text: String) -> PublicIPResult? {
        var fields: [String: String] = [:]
        guard !text.contains("\0") else { return nil }
        for line in text.split(whereSeparator: { $0 == "\n" || $0 == "\r" || $0 == "\r\n" }) {
            let pair = line.split(separator: "=", maxSplits: 1).map(String.init)
            if pair.count == 2 { fields[pair[0]] = pair[1] }
        }
        guard let raw = fields["ip"], let ip = validIP(raw) else { return nil }
        return PublicIPResult(ip: ip, countryCode: code(fields["loc"]))
    }
    static func ipify(_ text: String) -> PublicIPResult? {
        validIP(text.trimmingCharacters(in: CharacterSet(charactersIn: "\r\n"))).map { PublicIPResult(ip: $0) }
    }
    static func ipWho(_ data: Data) -> PublicIPResult? {
        struct Response: Decodable {
            struct Connection: Decodable { let isp: String?; let org: String? }
            let success: Bool
            let ip: String?
            let country: String?
            let country_code: String?
            let connection: Connection?
        }
        guard let value = try? JSONDecoder().decode(Response.self, from: data), value.success,
              let raw = value.ip, let ip = validIP(raw) else { return nil }
        return PublicIPResult(ip: ip, countryCode: code(value.country_code), country: nonempty(value.country),
                              isp: nonempty(value.connection?.isp) ?? nonempty(value.connection?.org))
    }
    static func ipInfo(_ data: Data) -> PublicIPResult? {
        struct Response: Decodable { let ip: String; let country: String?; let org: String? }
        guard let value = try? JSONDecoder().decode(Response.self, from: data), let ip = validIP(value.ip) else { return nil }
        let code = Self.code(value.country)
        return PublicIPResult(ip: ip, countryCode: code, country: countryName(forCode: code), isp: ispName(fromOrg: value.org))
    }
    /// ipinfo.io 的 org 形如「AS3462 Data Communication Business Group」：去掉開頭 AS 編號；只有編號時保留原字串。
    static func ispName(fromOrg org: String?) -> String? {
        guard let value = nonempty(org) else { return nil }
        guard let range = value.range(of: #"^AS[0-9]+\s+"#, options: .regularExpression) else { return value }
        return nonempty(String(value[range.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)) ?? value
    }
    /// 由兩碼國碼推得繁體中文國名；推不出時回傳 nil（畫面只顯示國碼）。
    static func countryName(forCode code: String?) -> String? {
        guard let code = nonempty(code?.trimmingCharacters(in: .whitespacesAndNewlines)),
              let name = Locale(identifier: "zh_TW").localizedString(forRegionCode: code), name != code else { return nil }
        return name
    }
    private static func code(_ raw: String?) -> String? {
        guard let value = nonempty(raw), value.utf8.count == 2,
              value.utf8.allSatisfy({ (65...90).contains($0) || (97...122).contains($0) }) else { return nil }
        return value.uppercased()
    }
    private static func nonempty(_ raw: String?) -> String? {
        guard let raw, raw.utf8.count <= 256,
              raw.rangeOfCharacter(from: .controlCharacters.union(.newlines)) == nil else { return nil }
        let value = raw.trimmingCharacters(in: .whitespaces)
        return value.isEmpty ? nil : value
    }
}

private final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}

final class PublicIPClient {
    private let fetch: (String) async -> Data?
    init(fetch: @escaping (String) async -> Data? = PublicIPClient.httpGet) {
        self.fetch = fetch
    }
    static let maxBytes = 65_536
    static func append(_ byte: UInt8, to data: inout Data) -> Bool {
        guard data.count < maxBytes, byte != 0 else { return false }
        data.append(byte)
        return true
    }
    private static func httpGet(_ address: String) async -> Data? {
        guard !Task.isCancelled, let url = URL(string: address) else { return nil }
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 5
        config.timeoutIntervalForResource = 5
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        let session = URLSession(configuration: config, delegate: NoRedirect(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        return await withTaskCancellationHandler {
            do {
                try Task.checkCancellation()
                let (stream, response) = try await session.bytes(from: url)
                guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode),
                      response.expectedContentLength <= Int64(Self.maxBytes) else { return nil }
                var data = Data()
                for try await byte in stream {
                    guard !Task.isCancelled, Self.append(byte, to: &data) else { return nil }
                }
                return Task.isCancelled ? nil : data
            } catch { return nil }
        } onCancel: { session.invalidateAndCancel() }
    }
    func address() async -> PublicIPResult? {
        guard !Task.isCancelled else { return nil }
        if let data = await fetch("https://1.1.1.1/cdn-cgi/trace"),
           let text = String(data: data, encoding: .utf8), let result = PublicIPParser.cloudflare(text) { return Task.isCancelled ? nil : result }
        guard !Task.isCancelled else { return nil }
        guard let data = await fetch("https://api.ipify.org"), let text = String(data: data, encoding: .utf8) else { return nil }
        return Task.isCancelled ? nil : PublicIPParser.ipify(text)
    }
    /// 國家/ISP：先查 ipinfo.io，失敗或 IP 與第一步不一致時退回 ipwho.is；兩者都只在 IP 一致時採用。
    func metadata(expectedIP: String) async -> PublicIPResult? {
        guard !Task.isCancelled else { return nil }
        if let data = await fetch("https://ipinfo.io/json"), let result = PublicIPParser.ipInfo(data), result.ip == expectedIP { return Task.isCancelled ? nil : result }
        guard !Task.isCancelled, let data = await fetch("https://ipwho.is/"),
              let result = PublicIPParser.ipWho(data), result.ip == expectedIP else { return nil }
        return Task.isCancelled ? nil : result
    }
}
