import Foundation

enum CameraRole: String, Codable, CaseIterable, Sendable, Identifiable {
    case face
    case dtl

    var id: String { rawValue }
    var title: String { self == .face ? "Face-On" : "Down-the-Line" }
    var shortTitle: String { self == .face ? "Face" : "DTL" }
}

struct CameraUnit: Identifiable, Equatable, Sendable {
    let role: CameraRole
    let baseURL: URL
    let hostname: String
    let healthy: Bool
    let ready: Bool
    let state: String
    let error: String?

    var id: CameraRole { role }
}

struct HealthResponse: Codable, Equatable, Sendable {
    let apiVersion: String
    let hostname: String
    let ok: Bool
    let role: CameraRole
}

struct StatusResponse: Codable, Equatable, Sendable {
    let role: CameraRole?
    let state: String?
    let latestAvailable: Bool?
    let error: String?
    let message: String?
    let ready: Bool?
    let busy: Bool?
    let recordingStartedAt: Double?
    let firstFrameCapturedAt: Double?
    let recordingActive: Bool?
    let previewError: String?

    private enum CodingKeys: String, CodingKey {
        case role, state, latestAvailable, error, message, ready, busy, recordingStartedAt, firstFrameCapturedAt
        case recordingActive, previewError
    }

    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            role: try values.decodeIfPresent(CameraRole.self, forKey: .role),
            state: try values.decodeIfPresent(String.self, forKey: .state),
            latestAvailable: try values.decodeIfPresent(Bool.self, forKey: .latestAvailable),
            error: try values.decodeIfPresent(String.self, forKey: .error),
            message: try values.decodeIfPresent(String.self, forKey: .message),
            ready: try values.decodeIfPresent(Bool.self, forKey: .ready),
            busy: try values.decodeIfPresent(Bool.self, forKey: .busy),
            recordingStartedAt: try? values.decode(Double.self, forKey: .recordingStartedAt),
            firstFrameCapturedAt: try? values.decode(Double.self, forKey: .firstFrameCapturedAt),
            recordingActive: try? values.decode(Bool.self, forKey: .recordingActive),
            previewError: try? values.decode(String.self, forKey: .previewError)
        )
    }

    init(role: CameraRole?, state: String?, latestAvailable: Bool?, error: String?, message: String?, ready: Bool?, busy: Bool?,
         recordingStartedAt: Double? = nil, firstFrameCapturedAt: Double? = nil,
         recordingActive: Bool? = nil, previewError: String? = nil) {
        self.role = role
        self.state = state
        self.latestAvailable = latestAvailable
        self.error = error
        self.message = message
        self.ready = ready
        self.busy = busy
        // Non-finite timestamps cannot be persisted by JSONEncoder. Keep the videos usable.
        self.recordingStartedAt = recordingStartedAt.flatMap { $0.isFinite ? $0 : nil }
        self.firstFrameCapturedAt = firstFrameCapturedAt.flatMap { $0.isFinite ? $0 : nil }
        self.recordingActive = recordingActive
        self.previewError = previewError
    }

    var isReadyForCapture: Bool {
        guard state?.lowercased() != "error" else { return false }
        if let ready { return ready }
        return !(busy ?? false)
    }

    var hasLatestVideo: Bool {
        state?.lowercased() == "ready" && latestAvailable == true
    }
}

struct RecordResponse: Codable, Equatable, Sendable {
    let accepted: Bool
    let sessionId: String?
    let error: String?
}

struct LatestResponse: Codable, Equatable, Sendable {
    let latestAvailable: Bool
    let sessionId: String?

    private enum CodingKeys: String, CodingKey { case latestAvailable, sessionId }
    private enum LegacyKeys: String, CodingKey { case available }

    init(latestAvailable: Bool, sessionId: String?) {
        self.latestAvailable = latestAvailable
        self.sessionId = sessionId
    }

    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        let legacy = try decoder.container(keyedBy: LegacyKeys.self)
        latestAvailable = try values.decodeIfPresent(Bool.self, forKey: .latestAvailable)
            ?? legacy.decodeIfPresent(Bool.self, forKey: .available)
            ?? false
        sessionId = try values.decodeIfPresent(String.self, forKey: .sessionId)
    }
}

struct CameraRecordingConfig: Codable, Equatable, Sendable {
    var width: Int
    var height: Int
    var fps: Int
    var bitrate: Int64
    var sensorMode: String
    var shutterUs: Int64?
    var denoise: String
    var autofocusMode: String
    var minimumValidFileSize: Int64
}

struct CameraConfig: Codable, Equatable, Sendable {
    var recording: CameraRecordingConfig
}

struct UpdateCameraConfigResponse: Codable, Equatable, Sendable {
    let updated: Bool
    let config: CameraConfig
}

struct CameraAPIErrorResponse: Codable, Sendable {
    let message: String?
    let error: String?
}

struct GolfSession: Identifiable, Equatable, Sendable {
    let id: String
    let faceVideoURL: URL
    let dtlVideoURL: URL
    let fps: Int
    // Origins of these media files. A trimmed file has its own origin even though
    // it shares the raw capture's timing diagnostics and manual correction.
    let faceRecordingStartedAtSeconds: Double?
    let dtlRecordingStartedAtSeconds: Double?
    let captureTiming: CaptureTimingMetadata?
    // Transient service condition, separate from the saved media timing.
    var previewWarning: String?

    init(id: String, faceVideoURL: URL, dtlVideoURL: URL, rawTiming: CaptureTimingMetadata?) {
        let origins = rawTiming?.selected
        self.init(id: id, faceVideoURL: faceVideoURL, dtlVideoURL: dtlVideoURL,
                  faceRecordingStartedAtSeconds: origins?.face, dtlRecordingStartedAtSeconds: origins?.dtl,
                  captureTiming: rawTiming)
    }

    init(
        id: String,
        faceVideoURL: URL,
        dtlVideoURL: URL,
        fps: Int = 30,
        faceRecordingStartedAtSeconds: Double? = nil,
        dtlRecordingStartedAtSeconds: Double? = nil,
        captureTiming: CaptureTimingMetadata? = nil
    ) {
        self.id = id
        self.faceVideoURL = faceVideoURL
        self.dtlVideoURL = dtlVideoURL
        self.fps = fps
        self.faceRecordingStartedAtSeconds = faceRecordingStartedAtSeconds
        self.dtlRecordingStartedAtSeconds = dtlRecordingStartedAtSeconds
        self.captureTiming = captureTiming
    }

    var mediaOffset: Double? {
        guard let face = faceRecordingStartedAtSeconds, let dtl = dtlRecordingStartedAtSeconds,
              (face - dtl).isFinite else { return nil }
        return face - dtl
    }

    var correctionKey: String? {
        guard faceVideoURL.isFileURL else { return nil }
        let directory = faceVideoURL.deletingLastPathComponent()
        let capture = directory.lastPathComponent == "processed" ? directory.deletingLastPathComponent() : directory
        return "impactCorrection." + capture.lastPathComponent
    }
}

struct CaptureTimingMetadata: Codable, Equatable, Sendable {
    enum Source: String {
        case firstFrame = "First-frame capture"
        case launch = "Camera launch"
        case phone = "Phone launch estimate"
        case unavailable = "Unavailable"
    }

    let faceRecordingStartedAtSeconds: Double?
    let dtlRecordingStartedAtSeconds: Double?
    var faceFirstFrameCapturedAtSeconds: Double? = nil
    var dtlFirstFrameCapturedAtSeconds: Double? = nil
    var observedOffsetLow: Double? = nil
    var observedOffsetHigh: Double? = nil

    var launchOffset: Double? {
        guard let f = faceRecordingStartedAtSeconds, let d = dtlRecordingStartedAtSeconds,
              f.isFinite, d.isFinite, (f - d).isFinite else { return nil }
        return f - d
    }

    private var firstFrames: (face: Double, dtl: Double)? {
        // Match the server's FrameWallClock sanity check, converted from ns to Unix seconds.
        let unixSeconds = 1_000_000_000.0..<4_000_000_000.0
        guard let face = faceFirstFrameCapturedAtSeconds, let dtl = dtlFirstFrameCapturedAtSeconds,
              unixSeconds.contains(face), unixSeconds.contains(dtl) else { return nil }
        return (face, dtl)
    }

    var firstFrameOffset: Double? { firstFrames.map { $0.face - $0.dtl } }

    var selected: (face: Double?, dtl: Double?, source: Source) {
        if let frames = firstFrames { return (frames.face, frames.dtl, .firstFrame) }

        // Phone uptime brackets publication of the launch timestamp only. Preserve
        // the original jitter allowance and midpoint fallback for launch pairs.
        let face = faceRecordingStartedAtSeconds, dtl = dtlRecordingStartedAtSeconds
        guard let offset = launchOffset, let face else { return (face, dtl, .unavailable) }
        guard let low = observedOffsetLow, let high = observedOffsetHigh,
              offset < low - 0.05 || offset > high + 0.05 else { return (face, dtl, .launch) }
        guard high >= low, high - low <= 0.2 else { return (face, nil, .unavailable) }
        return (face, face - (low + high) / 2, .phone)
    }
}

extension CaptureTimingMetadata {
    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        faceRecordingStartedAtSeconds = try values.decodeIfPresent(Double.self, forKey: .faceRecordingStartedAtSeconds)
        dtlRecordingStartedAtSeconds = try values.decodeIfPresent(Double.self, forKey: .dtlRecordingStartedAtSeconds)
        faceFirstFrameCapturedAtSeconds = try? values.decode(Double.self, forKey: .faceFirstFrameCapturedAtSeconds)
        dtlFirstFrameCapturedAtSeconds = try? values.decode(Double.self, forKey: .dtlFirstFrameCapturedAtSeconds)
        observedOffsetLow = try values.decodeIfPresent(Double.self, forKey: .observedOffsetLow)
        observedOffsetHigh = try values.decodeIfPresent(Double.self, forKey: .observedOffsetHigh)
    }
}

// Both positions refer to the same instant when DTL time = Face time + offset.
struct ReviewTimeline {
    let offset: Double
    let faceRange: ClosedRange<Double>

    init?(offset: Double, faceDuration: Double, dtlDuration: Double) {
        let lower = max(0, -offset)
        let upper = min(faceDuration, dtlDuration - offset)
        guard offset.isFinite, faceDuration.isFinite, dtlDuration.isFinite, upper > lower else { return nil }
        self.offset = offset
        faceRange = lower...upper
    }

    func pair(from role: CameraRole, seconds: Double) -> (face: Double, dtl: Double) {
        let face = min(faceRange.upperBound, max(faceRange.lowerBound, role == .face ? seconds : seconds - offset))
        return (face, face + offset)
    }

    func needsCorrection(face: Double, dtl: Double, frameSeconds: Double) -> Bool {
        faceRange.contains(face) && abs((face + offset) - dtl) > frameSeconds
    }
}

struct LocalCapture: Identifiable, Equatable, Sendable {
    let id: String
    let capturedAt: Date
    let faceBytes: Int64
    let dtlBytes: Int64
    let session: GolfSession

    var savedSwing: SavedSwing?

    var totalBytes: Int64 { faceBytes + dtlBytes }
}

struct SavedSwing: Codable, Equatable, Sendable {
    let faceFile: String
    let dtlFile: String
    let faceStart: Double?
    let dtlStart: Double?
    let duration: Double
    let originalDuration: Double

    func session(for raw: GolfSession) -> GolfSession? {
        let directory = raw.faceVideoURL.deletingLastPathComponent().appendingPathComponent("processed")
        guard [faceFile, dtlFile].allSatisfy({ !$0.contains("/") && $0.hasSuffix(".mp4") }) else { return nil }
        let face = directory.appendingPathComponent(faceFile)
        let dtl = directory.appendingPathComponent(dtlFile)
        guard FileManager.default.fileExists(atPath: face.path), FileManager.default.fileExists(atPath: dtl.path) else { return nil }
        return GolfSession(id: faceFile, faceVideoURL: face, dtlVideoURL: dtl, fps: raw.fps,
                           faceRecordingStartedAtSeconds: faceStart, dtlRecordingStartedAtSeconds: dtlStart,
                           captureTiming: raw.captureTiming)
    }
}

struct ReviewMedia: Equatable, Sendable {
    let raw: GolfSession
    var swing: GolfSession?
    var swingDuration: Double?
    var originalDuration: Double?

    func session(showSwing: Bool) -> GolfSession { showSwing ? swing ?? raw : raw }
}

enum OperatingMode: String, CaseIterable, Codable, Sendable {
    case demo = "Demo"
    case rest = "REST"
}

struct GolfCamSettings: Equatable, Codable, Sendable {
    static let defaultFaceURL = "http://golfcam-face.local:8080"
    static let defaultDTLURL = "http://golfcam-dtl.local:8080"

    var operatingMode: OperatingMode = .demo
    var faceURL: String = defaultFaceURL
    var dtlURL: String = defaultDTLURL
    var facePreviewRotation: Int = 90
    var dtlPreviewRotation: Int = 90
    var recordingDurationSeconds: Int = 10

    func url(for role: CameraRole) -> URL? {
        URL(string: role == .face ? faceURL.normalizedCameraURL : dtlURL.normalizedCameraURL)
    }

    func previewRotation(for role: CameraRole) -> Int {
        role == .face ? facePreviewRotation : dtlPreviewRotation
    }

    mutating func setPreviewRotation(_ value: Int, for role: CameraRole) {
        if role == .face { facePreviewRotation = value } else { dtlPreviewRotation = value }
    }

    private enum CodingKeys: String, CodingKey {
        case operatingMode, faceURL, dtlURL, facePreviewRotation, dtlPreviewRotation, recordingDurationSeconds
    }

    init(
        operatingMode: OperatingMode = .demo,
        faceURL: String = defaultFaceURL,
        dtlURL: String = defaultDTLURL,
        facePreviewRotation: Int = 90,
        dtlPreviewRotation: Int = 90,
        recordingDurationSeconds: Int = 10
    ) {
        self.operatingMode = operatingMode
        self.faceURL = faceURL
        self.dtlURL = dtlURL
        self.facePreviewRotation = facePreviewRotation
        self.dtlPreviewRotation = dtlPreviewRotation
        self.recordingDurationSeconds = recordingDurationSeconds
    }

    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        operatingMode = try values.decodeIfPresent(OperatingMode.self, forKey: .operatingMode) ?? .demo
        faceURL = try values.decodeIfPresent(String.self, forKey: .faceURL) ?? Self.defaultFaceURL
        dtlURL = try values.decodeIfPresent(String.self, forKey: .dtlURL) ?? Self.defaultDTLURL
        facePreviewRotation = try values.decodeIfPresent(Int.self, forKey: .facePreviewRotation) ?? 90
        dtlPreviewRotation = try values.decodeIfPresent(Int.self, forKey: .dtlPreviewRotation) ?? 90
        recordingDurationSeconds = try values.decodeIfPresent(Int.self, forKey: .recordingDurationSeconds) ?? 10
    }
}

struct CameraURLs: Codable, Equatable, Sendable {
    var face: URL?
    var dtl: URL?

    subscript(role: CameraRole) -> URL? {
        get { role == .face ? face : dtl }
        set {
            if role == .face { face = newValue }
            else { dtl = newValue }
        }
    }
}

struct DeviceIdentityResponse: Codable, Equatable, Sendable {
    let deviceId: String
    let hardwareRevision: String
    let role: CameraRole?
    let setupSsid: String
}

struct DeviceRoleRequest: Codable, Sendable { let role: CameraRole }

struct DeviceRoleUpdateResponse: Codable, Equatable, Sendable {
    let updated: Bool
    let device: DeviceIdentityResponse?
    let message: String?
}

struct GolfCamSystemMember: Codable, Equatable, Identifiable, Sendable {
    let deviceId: String
    var role: CameraRole?
    var baseURL: URL
    var id: String { deviceId }
}

struct GolfCamSystemMembership: Codable, Equatable, Sendable {
    var camera1: GolfCamSystemMember?
    var camera2: GolfCamSystemMember?

    var members: [GolfCamSystemMember] { [camera1, camera2].compactMap { $0 } }
    var hasValidPair: Bool { members.count == 2 && Set(members.map(\.deviceId)).count == 2 }
    var hasValidRoles: Bool { hasValidPair && Set(members.compactMap(\.role)) == Set(CameraRole.allCases) }

    mutating func add(_ member: GolfCamSystemMember) throws {
        guard !members.contains(where: { $0.deviceId == member.deviceId }) else {
            throw GolfCamError.provisioning("\(member.deviceId) is already part of this GolfCam system.")
        }
        if camera1 == nil { camera1 = member }
        else if camera2 == nil { camera2 = member }
        else { throw GolfCamError.provisioning("This GolfCam system already has two cameras.") }
    }

    mutating func assign(faceDeviceID: String) throws {
        guard hasValidPair, members.contains(where: { $0.deviceId == faceDeviceID }) else {
            throw GolfCamError.provisioning("Choose one system camera as Face-On.")
        }
        let firstRole: CameraRole = camera1?.deviceId == faceDeviceID ? .face : .dtl
        let secondRole: CameraRole = camera2?.deviceId == faceDeviceID ? .face : .dtl
        camera1?.role = firstRole
        camera2?.role = secondRole
    }

    mutating func remove(deviceID: String) {
        let remaining = members.filter { $0.deviceId != deviceID }
        camera1 = remaining.first
        camera2 = remaining.dropFirst().first
    }

    var roleURLs: CameraURLs {
        CameraURLs(
            face: members.first(where: { $0.role == .face })?.baseURL,
            dtl: members.first(where: { $0.role == .dtl })?.baseURL
        )
    }
}

struct ProvisioningStatus: Codable, Equatable, Sendable {
    let deviceId: String
    let hardwareRevision: String
    let role: CameraRole?
    let setupSsid: String
    let state: String
    let setupActive: Bool
    let error: String?
    let targetSsid: String?
}

struct ProvisioningNetwork: Codable, Equatable, Identifiable, Sendable {
    let ssid: String
    let signal: Int
    let security: String
    let inUse: Bool?
    var id: String { ssid }
    var isOpen: Bool { security.lowercased() == "open" || security.lowercased() == "none" }
}

struct ProvisioningNetworksResponse: Codable, Sendable {
    let networks: [ProvisioningNetwork]
    let scanMode: String?
    let manualSsidSupported: Bool?
}

struct ProvisionWiFiRequest: Codable, Sendable { let ssid: String; let password: String }
struct ProvisionWiFiResponse: Codable, Sendable {
    let accepted: Bool
    let deviceId: String?
    let ssid: String?
    let state: String?
    let error: String?
}

enum CaptureStage: String, Sendable {
    case preparing
    case recording
    case finalizing
    case processing
    case downloading
    case ready
}

extension String {
    var normalizedCameraURL: String { trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/")) }
}

enum GolfCamError: LocalizedError, Equatable, Sendable {
    case invalidURL(String)
    case noWiFi
    case http(stage: String, role: CameraRole?, code: Int, message: String)
    case camera(stage: String, role: CameraRole, message: String)
    case timeout
    case undersized(role: CameraRole, bytes: Int64)
    case saving(role: CameraRole, message: String)
    case captureInProgress
    case noActiveCapture
    case provisioning(String)
    case missingTiming(String)

    var errorDescription: String? {
        switch self {
        case .invalidURL(let value): return "Invalid camera URL: \(value)"
        case .noWiFi: return "No active Wi-Fi IPv4 network was found."
        case .http(let stage, let role, let code, let message):
            return "\(stage)\(role.map { " \($0.title)" } ?? "") failed (HTTP \(code)): \(message)"
        case .camera(let stage, let role, let message): return "\(stage) \(role.title) failed: \(message)"
        case .timeout: return "Capture timed out while waiting for both cameras."
        case .undersized(let role, let bytes): return "Downloading \(role.title) failed: video is only \(bytes) bytes."
        case .saving(let role, let message): return "Saving \(role.title) video failed: \(message)"
        case .captureInProgress: return "A capture is already in progress."
        case .noActiveCapture: return "No recording is active."
        case .provisioning(let message): return message
        case .missingTiming(let camera): return "\(camera) recording timing is missing; synchronized trimming is unavailable."
        }
    }
}
