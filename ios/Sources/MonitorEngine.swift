import Foundation
import Combine
import UserNotifications

@MainActor
final class MonitorEngine: ObservableObject {
    @Published var state = NetState()
    @Published private(set) var history: [IPHistoryEntry] = []
    @Published private(set) var message: String?
    @Published private(set) var notificationDenied = false
    let settings: AppSettings
    private var network: NetworkMonitor?
    private let client = PublicIPClient()
    private let probe = LatencyProbe()
    private let store = IPHistoryStore()
    private var detector = IPChangeDetector()
    private var failures = FailureTracker()
    private var pathAvailable = false
    private var ipLoop: Task<Void, Never>?
    private var latencyLoop: Task<Void, Never>?
    private var debounce: Task<Void, Never>?
    private var settingsToken: AnyCancellable?
    private var ipGeneration = UUID()
    private var latencyGeneration = UUID()
    @Published private(set) var started = false
    private var previousSettings: SettingsSnapshot?
    private struct SettingsSnapshot: Equatable {
        let publicIP: Bool
        let geo: Bool
        let alerts: Bool
        let latency: Bool
        let ipInterval: Int
        let latencyInterval: Int
    }
    init(settings: AppSettings) {
        self.settings = settings
        settings.permissionsChanged = { [weak self] in self?.applySettings() }
        reloadHistory()
    }
    func reloadHistory() {
        do { history = try store.read(); message = nil }
        catch { message = "無法讀取變動紀錄：\(error.localizedDescription)" }
    }
    func start() {
        guard !started else { return }
        started = true
        let monitor = NetworkMonitor()
        network = monitor
        monitor.start { [weak self, weak monitor] path in
            DispatchQueue.main.async {
                guard let self, let monitor, self.network === monitor else { return }
                self.receive(path)
            }
        }
        // objectWillChange 發出時屬性尚未寫入，排至下一個主執行緒工作讀取新值。
        settingsToken = settings.objectWillChange.sink { [weak self] _ in
            Task { @MainActor in self?.applySettings() }
        }
        applySettings()
    }
    private func applySettings() {
        guard started else { return }
        let next = SettingsSnapshot(publicIP: settings.queryIP, geo: settings.queryGeo,
                                    alerts: settings.queryIP && settings.ipChangeAlert,
                                    latency: settings.probeLatency, ipInterval: settings.ipPollSeconds,
                                    latencyInterval: settings.latencyPollSeconds)
        let old = previousSettings
        previousSettings = next
        if next.alerts && old?.alerts != true { Task { await requestNotifications() } }
        if old == nil || old?.publicIP != next.publicIP || old?.geo != next.geo || old?.alerts != next.alerts || old?.ipInterval != next.ipInterval {
            if !next.publicIP || old?.alerts != next.alerts { detector = IPChangeDetector(); state.lastIPChangeAt = nil }
            clearAddress()
            restartIPLoop()
        }
        if old == nil || old?.latency != next.latency || old?.latencyInterval != next.latencyInterval {
            restartLatencyLoop()
        }
    }
    private var needsIP: Bool { started && pathAvailable && settings.queryIP }
    func stop() {
        started = false
        network = nil
        pathAvailable = false
        debounce?.cancel()
        settingsToken = nil
        previousSettings = nil
        restartIPLoop()
        restartLatencyLoop()
        detector = IPChangeDetector()
        state = NetState()
    }
    private func clearAddress() {
        state.publicIP = nil
        state.ipCheckedAt = nil
        state.countryCode = nil
        state.country = nil
        state.isp = nil
    }
    private func receive(_ path: PathSnapshot) {
        pathAvailable = path.available
        state.connType = path.type
        state.vpnActive = path.vpn
        state.localIP = path.localIP
        ipLoop?.cancel()
        ipGeneration = UUID()
        clearAddress()
        restartLatencyLoop()
        state.lastUpdated = Date()
        debounce?.cancel()
        debounce = Task { [weak self] in
            do { try await Task.sleep(for: .milliseconds(1500)) } catch { return }
            self?.restartIPLoop()
        }
    }
    private func restartIPLoop() {
        ipLoop?.cancel()
        ipGeneration = UUID()
        let generation = ipGeneration
        guard needsIP else { return }
        ipLoop = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                await self.refreshIP(generation: generation)
                do { try await Task.sleep(for: .seconds(self.settings.ipPollSeconds)) } catch { return }
            }
        }
    }
    private func restartLatencyLoop() {
        latencyLoop?.cancel()
        latencyGeneration = UUID()
        let generation = latencyGeneration
        failures.reset()
        state.latencyMs = nil
        state.online = pathAvailable
        guard started, pathAvailable, settings.probeLatency else { return }
        latencyLoop = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                let value = await self.probe.measure()
                guard !Task.isCancelled, generation == self.latencyGeneration, self.started, self.settings.probeLatency else { return }
                self.state.latencyMs = value
                self.state.online = self.failures.observe(success: value != nil) && self.pathAvailable
                self.state.lastUpdated = Date()
                do { try await Task.sleep(for: .seconds(self.settings.latencyPollSeconds)) } catch { return }
            }
        }
    }
    private func refreshIP(generation: UUID) async {
        guard needsIP, !Task.isCancelled, generation == ipGeneration else { return }
        let response = await client.address()
        guard needsIP, !Task.isCancelled, generation == ipGeneration else { return }
        guard let address = response else { clearAddress(); return }
        var result = address
        let changed = state.publicIP != address.ip
        if !settings.queryGeo {
            result.countryCode = nil
        } else if changed || state.countryCode == nil || state.isp == nil {
            if let metadata = await client.metadata(expectedIP: address.ip), metadata.ip == address.ip {
                result.countryCode = metadata.countryCode ?? address.countryCode
                result.country = metadata.country
                result.isp = metadata.isp
            }
        } else {
            result.countryCode = address.countryCode ?? state.countryCode
            result.country = state.country
            result.isp = state.isp
        }
        guard !Task.isCancelled, generation == ipGeneration, needsIP else { return }
        state.publicIP = result.ip
        state.ipCheckedAt = Date()
        state.countryCode = result.countryCode
        state.country = result.country
        state.isp = result.isp
        state.lastUpdated = Date()
        if let change = detector.observe(result.ip) {
            state.lastIPChangeAt = Date()
            guard settings.ipChangeAlert else { return }
            let entry = IPHistoryEntry(time: Date(), oldIP: change.oldIP, newIP: change.newIP,
                                       country: result.country ?? result.countryCode, isp: result.isp,
                                       connType: state.connType, vpnActive: state.vpnActive)
            do { history = try store.append(entry, to: history) }
            catch { message = "無法儲存變動紀錄：\(error.localizedDescription)" }
            await notify()
        }
    }
    func clearHistory() {
        do { try store.clear(); history = []; message = nil }
        catch { message = "無法清空變動紀錄：\(error.localizedDescription)" }
    }
    func requestNotifications() async {
        guard started, settings.queryIP, settings.ipChangeAlert else { return }
        let center = UNUserNotificationCenter.current()
        do {
            let granted = try await center.requestAuthorization(options: [.alert, .sound])
            notificationDenied = !granted
        } catch { message = "通知授權失敗：\(error.localizedDescription)" }
    }
    func refreshNotificationStatus() async {
        let authorization = await UNUserNotificationCenter.current().notificationSettings()
        notificationDenied = authorization.authorizationStatus == .denied
    }
    private func notify() async {
        guard needsIP, !Task.isCancelled, settings.ipChangeAlert else { return }
        let content = UNMutableNotificationContent()
        content.title = "公網 IP 已變動"
        content.body = "位址已隱藏，請在 App 內查看。"
        content.sound = .default
        do {
            try await UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil))
        } catch { message = "無法發送通知：\(error.localizedDescription)" }
    }
}
