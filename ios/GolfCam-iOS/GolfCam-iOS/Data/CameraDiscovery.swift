import Foundation
import Network
import os
import Darwin

struct ActiveSubnet: Equatable, Sendable {
    let address: UInt32
    let prefixLength: Int

    var addressString: String { Self.string(address) }
    var mask: UInt32 { prefixLength == 0 ? 0 : UInt32.max << (32 - prefixLength) }
    var network: UInt32 { address & mask }
    var broadcast: UInt32 { network | ~mask }
    var cidr: String { "\(Self.string(network))/\(prefixLength)" }

    func candidates(maximum: Int = 1_024) -> [String] {
        guard prefixLength <= 30, maximum > 0, broadcast > network + 1 else { return [] }
        let first = UInt64(network) + 1
        let last = UInt64(broadcast) - 1
        let count = min(UInt64(maximum), last - first + 1)
        let half = count / 2
        let preferred = UInt64(address) > half ? UInt64(address) - half : first
        let start = min(max(first, preferred), last - count + 1)
        return (start..<(start + count)).compactMap { candidate in
            UInt32(candidate) == address ? nil : Self.string(UInt32(candidate))
        }
    }

    static func string(_ value: UInt32) -> String {
        "\((value >> 24) & 255).\((value >> 16) & 255).\((value >> 8) & 255).\(value & 255)"
    }
}

protocol ActiveSubnetProviding: Sendable { func activeWiFiSubnet() throws -> ActiveSubnet }

struct SystemActiveSubnetProvider: ActiveSubnetProviding {
    func activeWiFiSubnet() throws -> ActiveSubnet {
        var pointer: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&pointer) == 0, let first = pointer else { throw GolfCamError.noWiFi }
        defer { freeifaddrs(pointer) }
        for item in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let interface = item.pointee
            guard let rawAddress = interface.ifa_addr,
                  let rawMask = interface.ifa_netmask,
                  String(cString: interface.ifa_name) == "en0",
                  rawAddress.pointee.sa_family == UInt8(AF_INET),
                  (interface.ifa_flags & UInt32(IFF_UP)) != 0 else { continue }
            let address = rawAddress.withMemoryRebound(to: sockaddr_in.self, capacity: 1) {
                UInt32(bigEndian: $0.pointee.sin_addr.s_addr)
            }
            let mask = rawMask.withMemoryRebound(to: sockaddr_in.self, capacity: 1) {
                UInt32(bigEndian: $0.pointee.sin_addr.s_addr)
            }
            return ActiveSubnet(address: address, prefixLength: mask.nonzeroBitCount)
        }
        throw GolfCamError.noWiFi
    }
}

protocol PortProbing: Sendable { func isOpen(host: String, port: UInt16) async -> Bool }

struct NetworkPortProbe: PortProbing {
    let timeout: Duration
    init(timeout: Duration = .milliseconds(350)) { self.timeout = timeout }

    func isOpen(host: String, port: UInt16) async -> Bool {
        await withCheckedContinuation { continuation in
            let connection = NWConnection(host: NWEndpoint.Host(host), port: NWEndpoint.Port(rawValue: port)!, using: .tcp)
            let completed = OSAllocatedUnfairLock(initialState: false)
            let finish: @Sendable (Bool) -> Void = { result in
                let first = completed.withLock { completed in
                    if completed { return false }
                    completed = true
                    return true
                }
                guard first else { return }
                connection.cancel()
                continuation.resume(returning: result)
            }
            connection.stateUpdateHandler = { state in
                switch state {
                case .ready: finish(true)
                case .failed, .cancelled: finish(false)
                default: break
                }
            }
            connection.start(queue: .global(qos: .utility))
            let components = timeout.components
            let seconds = Double(components.seconds) + Double(components.attoseconds) / 1e18
            DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + seconds) { finish(false) }
        }
    }
}

enum DiscoveryPhase: Equatable, Sendable {
    case checkingCached
    case checkingConfigured
    case determiningNetwork
    case scanning(subnet: String, current: Int, total: Int)
    case found(CameraRole)
    case complete

    var message: String {
        switch self {
        case .checkingCached: return "Checking cached cameras"
        case .checkingConfigured: return "Checking configured URLs"
        case .determiningNetwork: return "Determining network"
        case .scanning(let subnet, let current, let total): return "Scanning \(subnet) · \(current)/\(total)"
        case .found(.face): return "Face-On found"
        case .found(.dtl): return "DTL found"
        case .complete: return "Camera scan complete"
        }
    }
}

struct DiscoveryResult: Sendable {
    let cameras: [CameraRole: CameraUnit]
    let urls: CameraURLs
    let subnet: ActiveSubnet?
    let scanned: Int
    let candidates: Int
    let portMatches: Int
    let diagnostics: [String]
}

actor CameraDiscovery {
    private let subnetProvider: ActiveSubnetProviding
    private let portProbe: PortProbing
    private let client: CameraHTTPClient
    private let concurrency: Int

    init(
        subnetProvider: ActiveSubnetProviding = SystemActiveSubnetProvider(),
        portProbe: PortProbing = NetworkPortProbe(),
        client: CameraHTTPClient = URLSessionCameraClient.shared,
        concurrency: Int = 24
    ) {
        self.subnetProvider = subnetProvider
        self.portProbe = portProbe
        self.client = client
        self.concurrency = max(1, concurrency)
    }

    func discover(
        cached: CameraURLs,
        configured: CameraURLs,
        progress: @escaping @Sendable (DiscoveryPhase) async -> Void
    ) async -> DiscoveryResult {
        var found: [CameraRole: CameraUnit] = [:]
        var diagnostics: [String] = []

        await progress(.checkingCached)
        await check(urls: cached, found: &found, diagnostics: &diagnostics, progress: progress)
        if found.count < 2 {
            await progress(.checkingConfigured)
            await check(urls: configured, found: &found, diagnostics: &diagnostics, progress: progress)
        }
        guard found.count < 2 else {
            await progress(.complete)
            return DiscoveryResult(cameras: found, urls: urls(from: found), subnet: nil, scanned: 0, candidates: 0, portMatches: 0, diagnostics: diagnostics)
        }

        await progress(.determiningNetwork)
        let subnet: ActiveSubnet
        do { subnet = try subnetProvider.activeWiFiSubnet() }
        catch {
            diagnostics.append(error.localizedDescription)
            return DiscoveryResult(cameras: found, urls: urls(from: found), subnet: nil, scanned: 0, candidates: 0, portMatches: 0, diagnostics: diagnostics)
        }
        let candidates = subnet.candidates()
        var scanned = 0
        var matches = 0
        for batchStart in stride(from: 0, to: candidates.count, by: concurrency) {
            if Task.isCancelled { break }
            let batch = Array(candidates[batchStart..<min(candidates.count, batchStart + concurrency)])
            let openHosts = await withTaskGroup(of: String?.self) { group in
                for host in batch {
                    group.addTask { await self.portProbe.isOpen(host: host, port: 8080) ? host : nil }
                }
                var values: [String] = []
                for await host in group { if let host { values.append(host) } }
                return values
            }
            scanned += batch.count
            matches += openHosts.count
            await progress(.scanning(subnet: subnet.cidr, current: scanned, total: candidates.count))
            let scanURLs = openHosts.compactMap { URL(string: "http://\($0):8080") }
            for url in scanURLs {
                guard let unit = await identify(url: url) else { continue }
                if found[unit.role] == nil {
                    found[unit.role] = unit
                    await progress(.found(unit.role))
                }
            }
            if found.count == 2 { break }
        }
        diagnostics.append("phone \(subnet.addressString)/\(subnet.prefixLength) • \(scanned)/\(candidates.count) scanned • \(matches) port 8080 matches")
        await progress(.complete)
        return DiscoveryResult(cameras: found, urls: urls(from: found), subnet: subnet, scanned: scanned, candidates: candidates.count, portMatches: matches, diagnostics: diagnostics)
    }

    func findDevice(deviceID: String, preferredURLs: [URL] = []) async -> GolfCamSystemMember? {
        var checked = Set<String>()
        for url in preferredURLs where checked.insert(url.absoluteString).inserted {
            if let identity = try? await client.device(at: url).value, identity.deviceId == deviceID {
                return GolfCamSystemMember(deviceId: deviceID, role: identity.role, baseURL: url)
            }
        }
        guard let subnet = try? subnetProvider.activeWiFiSubnet() else { return nil }
        let candidates = subnet.candidates().compactMap { URL(string: "http://\($0):8080") }
        for batchStart in stride(from: 0, to: candidates.count, by: concurrency) {
            let batch = Array(candidates[batchStart..<min(candidates.count, batchStart + concurrency)])
            let match = await withTaskGroup(of: GolfCamSystemMember?.self, returning: GolfCamSystemMember?.self) { group in
                for url in batch {
                    group.addTask {
                        guard await self.portProbe.isOpen(host: url.host ?? "", port: 8080),
                              let identity = try? await self.client.device(at: url).value,
                              identity.deviceId == deviceID else { return nil }
                        return GolfCamSystemMember(deviceId: deviceID, role: identity.role, baseURL: url)
                    }
                }
                for await value in group { if let value { group.cancelAll(); return value } }
                return nil
            }
            if let match { return match }
        }
        return nil
    }

    private func check(
        urls: CameraURLs,
        found: inout [CameraRole: CameraUnit],
        diagnostics: inout [String],
        progress: @escaping @Sendable (DiscoveryPhase) async -> Void
    ) async {
        for expected in CameraRole.allCases where found[expected] == nil {
            guard let url = urls[expected], let unit = await identify(url: url) else { continue }
            guard unit.role == expected else {
                diagnostics.append("\(url.absoluteString) returned role \(unit.role.rawValue), expected \(expected.rawValue)")
                continue
            }
            found[expected] = unit
            await progress(.found(expected))
        }
    }

    private func identify(url: URL) async -> CameraUnit? {
        do {
            let health = try await client.health(at: url)
            guard health.ok else { return nil }
            let status = try await client.status(at: url).value
            let error = status.state?.lowercased() == "error" ? (status.error ?? status.message ?? "Camera error") : nil
            return CameraUnit(role: health.role, baseURL: url, hostname: health.hostname, healthy: true, ready: status.isReadyForCapture && error == nil, state: status.state ?? "unknown", error: error)
        } catch { return nil }
    }

    private func urls(from cameras: [CameraRole: CameraUnit]) -> CameraURLs {
        CameraURLs(face: cameras[.face]?.baseURL, dtl: cameras[.dtl]?.baseURL)
    }
}
