import Foundation
import Network
import CFNetwork
import Darwin

struct PathSnapshot {
    let type: ConnectionType
    let available: Bool
    let vpn: Bool
    let localIP: String?
}

final class NetworkMonitor {
    private let monitor = NWPathMonitor()
    private let queue = DispatchQueue(label: "IPMonitor.path")
    func start(onChange: @escaping (PathSnapshot) -> Void) {
        monitor.pathUpdateHandler = { path in
            let type: ConnectionType
            if path.status != .satisfied { type = .none }
            else if path.usesInterfaceType(.wifi) { type = .wifi }
            else if path.usesInterfaceType(.cellular) { type = .cellular }
            else if path.usesInterfaceType(.wiredEthernet) { type = .wired }
            else { type = .other }
            onChange(PathSnapshot(type: type, available: path.status == .satisfied,
                                  vpn: Self.vpnActive(), localIP: Self.localIPv4(type: type)))
        }
        monitor.start(queue: queue)
    }
    deinit { monitor.cancel() }
    static func vpnActive() -> Bool {
        guard let settings = CFNetworkCopySystemProxySettings()?.takeRetainedValue() as? [String: Any],
              let scoped = settings["__SCOPED__"] as? [String: Any] else { return false }
        return scoped.keys.contains { name in
            ["tap", "tun", "ppp", "ipsec", "utun"].contains { name.lowercased().contains($0) }
        }
    }
    static func localIPv4(type: ConnectionType) -> String? {
        let desired = type == .cellular ? "pdp_ip0" : "en0"
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0 else { return nil }
        defer { freeifaddrs(head) }
        var current = head
        while let entry = current {
            defer { current = entry.pointee.ifa_next }
            guard let address = entry.pointee.ifa_addr, address.pointee.sa_family == UInt8(AF_INET),
                  String(cString: entry.pointee.ifa_name) == desired else { continue }
            var buffer = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            if getnameinfo(address, socklen_t(address.pointee.sa_len), &buffer, socklen_t(buffer.count), nil, 0, NI_NUMERICHOST) == 0 {
                return String(cString: buffer)
            }
        }
        return nil
    }
}

final class LatencyProbe {
    func measure() async -> Int? {
        guard !Task.isCancelled else { return nil }
        if let first = await attempt("1.1.1.1") { return first }
        guard !Task.isCancelled else { return nil }
        return await attempt("8.8.8.8")
    }
    private func attempt(_ host: String) async -> Int? {
        let attempt = TCPAttempt(host: host)
        return await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in attempt.start(continuation) }
        } onCancel: { attempt.cancel() }
    }
}

// 完成、逾時和取消都在同一條序列佇列收斂，確保 continuation 只恢復一次。
private final class TCPAttempt: @unchecked Sendable {
    private let queue = DispatchQueue(label: "IPMonitor.tcp")
    private let connection: NWConnection
    private var continuation: CheckedContinuation<Int?, Never>?
    private var completed = false
    private var cancelled = false
    private var timeout: DispatchWorkItem?
    init(host: String) { connection = NWConnection(host: NWEndpoint.Host(host), port: 443, using: .tcp) }
    func start(_ continuation: CheckedContinuation<Int?, Never>) {
        queue.async {
            self.continuation = continuation
            guard !self.cancelled else { self.finish(nil); return }
            let start = DispatchTime.now().uptimeNanoseconds
            self.connection.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    self.finish(Int((DispatchTime.now().uptimeNanoseconds - start) / 1_000_000))
                case .failed, .cancelled: self.finish(nil)
                default: break
                }
            }
            let timeout = DispatchWorkItem { self.finish(nil) }
            self.timeout = timeout
            self.queue.asyncAfter(deadline: .now() + 2, execute: timeout)
            self.connection.start(queue: self.queue)
        }
    }
    func cancel() { queue.async { self.cancelled = true; if self.continuation != nil { self.finish(nil) } } }
    private func finish(_ value: Int?) {
        guard !completed else { return }
        completed = true
        timeout?.cancel()
        timeout = nil
        connection.stateUpdateHandler = nil
        connection.cancel()
        continuation?.resume(returning: value)
        continuation = nil
    }
}
