import Combine
import Foundation
import NetworkExtension

protocol ProvisioningClient: Sendable {
    func status() async throws -> ProvisioningStatus
    func networks() async throws -> [ProvisioningNetwork]
    func submit(ssid: String, password: String) async throws -> ProvisionWiFiResponse
}

final class URLSessionProvisioningClient: ProvisioningClient, @unchecked Sendable {
    static let baseURL = URL(string: "http://192.168.4.1:8090")!
    private let session: URLSession
    init(session: URLSession? = nil) {
        if let session { self.session = session }
        else {
            let configuration = URLSessionConfiguration.ephemeral
            configuration.waitsForConnectivity = true
            configuration.timeoutIntervalForRequest = 15
            configuration.timeoutIntervalForResource = 20
            self.session = URLSession(configuration: configuration)
        }
    }

    func status() async throws -> ProvisioningStatus { try await request(path: "provision/status") }
    func networks() async throws -> [ProvisioningNetwork] {
        let response: ProvisioningNetworksResponse = try await request(path: "provision/networks")
        return response.networks.sorted { $0.signal > $1.signal }
    }
    func submit(ssid: String, password: String) async throws -> ProvisionWiFiResponse {
        try await request(path: "provision/wifi", method: "POST", body: JSONEncoder().encode(ProvisionWiFiRequest(ssid: ssid, password: password)))
    }

    private func request<T: Decodable>(path: String, method: String = "GET", body: Data? = nil) async throws -> T {
        var request = URLRequest(url: path.split(separator: "/").reduce(Self.baseURL) { $0.appending(path: String($1)) })
        request.httpMethod = method
        request.httpBody = body
        request.timeoutInterval = 15
        request.setValue("close", forHTTPHeaderField: "Connection")
        if body != nil { request.setValue("application/json", forHTTPHeaderField: "Content-Type") }
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw GolfCamError.provisioning("The camera provisioning service rejected the request.")
        }
        return try JSONDecoder().decode(T.self, from: data)
    }
}

enum AddGolfCamStep: Equatable {
    case enterSetupNetwork
    case connecting
    case chooseWiFi
    case enterPassword
    case transitioning
    case assignRoles
    case verifying
    case complete
    case failed(String)
}

@MainActor
final class AddGolfCamViewModel: ObservableObject {
    @Published private(set) var step: AddGolfCamStep = .enterSetupNetwork
    @Published var setupPassphrase = ""
    @Published var setupSSID = "GolfCam-Setup-"
    @Published private(set) var setupStatus: ProvisioningStatus?
    @Published private(set) var networks: [ProvisioningNetwork] = []
    @Published var selectedNetwork: ProvisioningNetwork?
    @Published var manualSSID = ""
    @Published var homePassword = ""
    @Published private(set) var membership: GolfCamSystemMembership
    @Published var faceDeviceID = ""
    @Published private(set) var message = ""

    private let provisioning: any ProvisioningClient
    private let cameraClient: any CameraHTTPClient
    private let discovery: CameraDiscovery
    private let store: SettingsStore
    private var task: Task<Void, Never>?
    private var reprovisionDeviceID: String?

    init(store: SettingsStore, provisioning: any ProvisioningClient = URLSessionProvisioningClient(),
         cameraClient: any CameraHTTPClient = URLSessionCameraClient.shared, discovery: CameraDiscovery? = nil) {
        self.store = store
        self.provisioning = provisioning
        self.cameraClient = cameraClient
        self.discovery = discovery ?? CameraDiscovery(client: cameraClient)
        self.membership = store.systemMembership()
    }

    deinit { task?.cancel() }

    func connectToSetupNetwork() {
        guard task == nil else { return }
        let ssid = setupSSID.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.deviceID(forSetupSSID: ssid) != nil else {
            step = .failed("Enter the camera network shown as GolfCam-Setup-XXXX."); return
        }
        guard (8...63).contains(setupPassphrase.utf8.count), setupPassphrase.utf8.allSatisfy({ (32...126).contains($0) }) else {
            step = .failed("Enter the setup passphrase for this camera (8–63 printable ASCII characters)."); return
        }
        let passphrase = setupPassphrase
        setupPassphrase = ""
        step = .connecting; message = "Joining \(ssid)…"
        task = Task { [weak self] in
            guard let self else { return }
            defer { task = nil }
            do {
                try await Self.join(ssid: ssid, passphrase: passphrase)
                let status = try await provisioning.status()
                guard status.setupActive, status.setupSsid == ssid else { throw GolfCamError.provisioning("The selected camera is not in setup mode.") }
                guard !membership.members.contains(where: { $0.deviceId == status.deviceId }) || reprovisionDeviceID == status.deviceId else {
                    throw GolfCamError.provisioning("\(status.deviceId) is already part of this GolfCam system.")
                }
                setupStatus = status
                networks = try await provisioning.networks()
                step = .chooseWiFi
                message = "Choose the Wi-Fi network for this camera. The cached list may be incomplete."
            } catch { step = .failed(error.localizedDescription) }
        }
    }

    func choose(_ network: ProvisioningNetwork) {
        selectedNetwork = network
        manualSSID = network.ssid
        homePassword = ""
        step = network.isOpen ? .enterPassword : .enterPassword
    }

    func useManualSSID() { selectedNetwork = nil; manualSSID = ""; homePassword = ""; step = .enterPassword }

    func submitWiFi() {
        guard task == nil, let status = setupStatus else { return }
        let ssid = manualSSID.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !ssid.isEmpty else { step = .failed("Enter the Wi-Fi network name."); return }
        task = Task { [weak self] in
            guard let self else { return }
            defer { task = nil }
            do {
                let response = try await provisioning.submit(ssid: ssid, password: homePassword)
                guard response.accepted else { throw GolfCamError.provisioning(response.error ?? "The camera did not accept the Wi-Fi details.") }
                homePassword = ""
                NEHotspotConfigurationManager.shared.removeConfiguration(forSSID: setupSSID)
                step = .transitioning; message = "Camera accepted the details. Reconnecting and finding \(status.deviceId)…"
                let member = try await rediscover(deviceID: status.deviceId)
                var value = membership
                if reprovisionDeviceID == status.deviceId {
                    if value.camera1?.deviceId == status.deviceId {
                        value.camera1?.baseURL = member.baseURL
                    } else if value.camera2?.deviceId == status.deviceId {
                        value.camera2?.baseURL = member.baseURL
                    }
                } else { try value.add(member) }
                membership = value
                try store.saveSystemMembership(value)
                if reprovisionDeviceID != nil {
                    store.cache(value.roleURLs); reprovisionDeviceID = nil; step = .complete; message = "Camera Wi-Fi was changed and its address was refreshed."
                } else if value.hasValidPair { faceDeviceID = value.camera1?.deviceId ?? ""; step = .assignRoles }
                else { setupSSID = "GolfCam-Setup-"; setupStatus = nil; networks = []; step = .enterSetupNetwork; message = "Camera 1 saved. Add Camera 2." }
            } catch { homePassword = ""; step = .failed(error.localizedDescription) }
        }
    }

    func saveRoles() {
        guard task == nil else { return }
        task = Task { [weak self] in
            guard let self else { return }
            defer { task = nil }
            do {
                var value = membership
                try value.assign(faceDeviceID: faceDeviceID)
                step = .verifying
                for member in value.members {
                    guard let role = member.role else { continue }
                    let response = try await cameraClient.updateRole(at: member.baseURL, role: role)
                    guard response.value.updated else { throw GolfCamError.provisioning("\(member.deviceId) rejected its role.") }
                    let identity = try await cameraClient.device(at: member.baseURL).value
                    let health = try await cameraClient.health(at: member.baseURL)
                    guard identity.deviceId == member.deviceId, identity.role == role, health.ok else {
                        throw GolfCamError.provisioning("\(member.deviceId) could not be verified.")
                    }
                }
                membership = value
                try store.saveSystemMembership(value)
                store.cache(value.roleURLs)
                var settings = store.settings
                settings.operatingMode = .rest
                if let face = value.roleURLs.face { settings.faceURL = face.absoluteString.normalizedCameraURL }
                if let dtl = value.roleURLs.dtl { settings.dtlURL = dtl.absoluteString.normalizedCameraURL }
                try store.save(settings)
                step = .complete; message = "Both cameras are online and ready."
            } catch { step = .failed(error.localizedDescription) }
        }
    }

    func retry() { step = setupStatus == nil ? .enterSetupNetwork : .chooseWiFi }
    func remove(deviceID: String) { var value = membership; value.remove(deviceID: deviceID); membership = value; try? store.saveSystemMembership(value) }
    func resetSystem() { membership = GolfCamSystemMembership(); store.resetSystemMembership(resetOnboarding: true); step = .enterSetupNetwork }
    func changeWiFi(for member: GolfCamSystemMember) {
        reprovisionDeviceID = member.deviceId
        setupSSID = "GolfCam-Setup-" + member.deviceId.replacingOccurrences(of: "GC-", with: "")
        setupStatus = nil; networks = []; message = "Put this camera in setup mode, then reconnect it."
        step = .enterSetupNetwork
    }

    private func rediscover(deviceID: String) async throws -> GolfCamSystemMember {
        for delay in [0, 2, 3, 5, 7, 10, 12, 13] {
            try Task.checkCancellation()
            if delay > 0 { try await Task.sleep(for: .seconds(delay)) }
            let configured = CameraURLs(face: store.settings.url(for: .face), dtl: store.settings.url(for: .dtl))
            let preferred = [store.cachedURLs().face, store.cachedURLs().dtl, configured.face, configured.dtl].compactMap { $0 }
            if let member = await discovery.findDevice(deviceID: deviceID, preferredURLs: preferred) { return member }
        }
        throw GolfCamError.provisioning("The camera accepted Wi-Fi details but was not found on the home network. Retry discovery without resending the password.")
    }

    private static func join(ssid: String, passphrase: String) async throws {
        let configuration = NEHotspotConfiguration(ssid: ssid, passphrase: passphrase, isWEP: false)
        configuration.joinOnce = true
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            NEHotspotConfigurationManager.shared.apply(configuration) { error in
                if let hotspot = error as NSError?,
                   hotspot.domain == NEHotspotConfigurationErrorDomain,
                   hotspot.code == NEHotspotConfigurationError.alreadyAssociated.rawValue {
                    continuation.resume()
                } else if let error { continuation.resume(throwing: error) }
                else { continuation.resume() }
            }
        }
    }

    static func deviceID(forSetupSSID ssid: String) -> String? {
        guard ssid.hasPrefix("GolfCam-Setup-") else { return nil }
        let suffix = String(ssid.dropFirst("GolfCam-Setup-".count))
        guard suffix.range(of: "^[A-Z0-9]{4,32}$", options: .regularExpression) != nil else { return nil }
        return "GC-\(suffix)"
    }
}
