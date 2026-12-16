import Foundation
import Combine

enum ConnectionType: String, Codable, CaseIterable {
    case wifi, cellular, wired, other, none
    var title: String {
        switch self {
        case .wifi: return "Wi-Fi"
        case .cellular: return "行動網路"
        case .wired: return "有線"
        case .other: return "其他"
        case .none: return "無網路"
        }
    }
}

struct NetState: Equatable {
    var connType: ConnectionType = .none
    var vpnActive = false
    var localIP: String?
    var publicIP: String?
    var ipCheckedAt: Date?
    var countryCode: String?
    var country: String?
    var isp: String?
    var latencyMs: Int?
    var online = false
    var lastIPChangeAt: Date?
    var lastUpdated = Date()
}

enum OverlayStyle: String, CaseIterable {
    case simple, full
    var title: String { self == .simple ? "簡潔" : "完整" }
}

enum WindowTextSize: String, CaseIterable {
    case small, medium, large
    var title: String {
        switch self { case .small: return "小"; case .medium: return "中"; case .large: return "大" }
    }
    var points: CGFloat {
        switch self { case .small: return 23; case .medium: return 28; case .large: return 34 }
    }
}

final class AppSettings: ObservableObject {
    private let defaults: UserDefaults
    // 外查授權只屬於本次開啟，舊版顯示偏好不得成為授權。
    var permissionsChanged: (() -> Void)?
    @Published var queryIP = false { didSet {
        if !queryIP { queryGeo = false; ipChangeAlert = false }
        permissionsChanged?()
    } }
    @Published var queryGeo = false { didSet { permissionsChanged?() } }
    @Published var probeLatency = false { didSet { permissionsChanged?() } }
    @Published var showPublicIP: Bool { didSet { defaults.set(showPublicIP, forKey: "showPublicIP") } }
    @Published var showConnInfo: Bool { didSet { defaults.set(showConnInfo, forKey: "showConnInfo") } }
    @Published var showLatency: Bool { didSet { defaults.set(showLatency, forKey: "showLatency") } }
    @Published var ipChangeAlert = false { didSet { permissionsChanged?() } }
    @Published var ipPollSeconds: Int { didSet { defaults.set(ipPollSeconds, forKey: "ipPollSeconds") } }
    @Published var latencyPollSeconds: Int { didSet { defaults.set(latencyPollSeconds, forKey: "latencyPollSeconds") } }
    @Published var overlayStyle: OverlayStyle { didSet { defaults.set(overlayStyle.rawValue, forKey: "overlayStyle") } }
    @Published var textSize: WindowTextSize { didSet { defaults.set(textSize.rawValue, forKey: "textSize") } }
    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        func enabled(_ key: String) -> Bool { defaults.object(forKey: key) as? Bool ?? true }
        showPublicIP = enabled("showPublicIP")
        showConnInfo = enabled("showConnInfo")
        showLatency = enabled("showLatency")
        let ip = defaults.integer(forKey: "ipPollSeconds")
        ipPollSeconds = [15, 30, 60, 120].contains(ip) ? ip : 30
        let latency = defaults.integer(forKey: "latencyPollSeconds")
        latencyPollSeconds = [3, 5, 10].contains(latency) ? latency : 5
        overlayStyle = OverlayStyle(rawValue: defaults.string(forKey: "overlayStyle") ?? "") ?? .simple
        textSize = WindowTextSize(rawValue: defaults.string(forKey: "textSize") ?? "") ?? .medium
    }
}

struct IPChange: Equatable {
    let oldIP: String
    let newIP: String
}

struct IPChangeDetector {
    private(set) var lastValidIP: String?
    mutating func observe(_ value: String?) -> IPChange? {
        guard let value = value?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else { return nil }
        let old = lastValidIP
        lastValidIP = value
        guard let old, old != value else { return nil }
        return IPChange(oldIP: old, newIP: value)
    }
}

struct FailureTracker {
    private(set) var consecutiveFailures = 0
    mutating func observe(success: Bool) -> Bool {
        consecutiveFailures = success ? 0 : consecutiveFailures + 1
        return consecutiveFailures < 3
    }
    mutating func reset() { consecutiveFailures = 0 }
}

struct IPHistoryEntry: Codable, Identifiable, Equatable {
    var id = UUID()
    let time: Date
    let oldIP: String
    let newIP: String
    let country: String?
    let isp: String?
    let connType: ConnectionType
    let vpnActive: Bool
}

final class IPHistoryStore {
    private(set) var writeLocked = true
    private var failedRead = false
    private var seenFile = false
    let fileURL: URL
    init(fileURL: URL? = nil) {
        self.fileURL = fileURL ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("IPMonitor", isDirectory: true).appendingPathComponent("history.json")
    }
    static func limited(_ entries: [IPHistoryEntry]) -> [IPHistoryEntry] { Array(entries.suffix(50)) }
    func read() throws -> [IPHistoryEntry] {
        writeLocked = true
        let data: Data
        do {
            data = try Data(contentsOf: fileURL)
        } catch {
            let failure = error as NSError
            if !seenFile && !failedRead && failure.domain == NSCocoaErrorDomain &&
                failure.code == NSFileReadNoSuchFileError {
                writeLocked = false
                return []
            }
            failedRead = true
            throw error
        }
        seenFile = true
        try protect(fileURL)
        let result = try JSONDecoder().decode([IPHistoryEntry].self, from: data)
        writeLocked = false
        return Self.limited(result)
    }
    private func protect(_ url: URL) throws {
        #if os(iOS)
        var target = url
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try target.setResourceValues(values)
        try FileManager.default.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: url.path)
        #endif
    }
    private func requireCurrent(_ expected: [IPHistoryEntry]? = nil) throws {
        guard !writeLocked else { throw CocoaError(.fileWriteNoPermission) }
        let current = try read()
        if let expected, expected != current {
            writeLocked = true
            throw CocoaError(.fileReadCorruptFile)
        }
    }
    func append(_ entry: IPHistoryEntry, to entries: [IPHistoryEntry]) throws -> [IPHistoryEntry] {
        try requireCurrent(entries)
        let result = Self.limited(entries + [entry])
        try save(result)
        return result
    }
    func clear() throws { try requireCurrent(); try save([]) }
    private func save(_ entries: [IPHistoryEntry]) throws {
        try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        writeLocked = true
        try protect(fileURL.deletingLastPathComponent())
        try JSONEncoder().encode(entries).write(to: fileURL, options: [.atomic, .completeFileProtection])
        seenFile = true
        try protect(fileURL)
        writeLocked = false
    }
}
