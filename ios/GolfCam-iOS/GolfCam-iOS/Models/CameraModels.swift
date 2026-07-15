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

    var isReadyForCapture: Bool {
        guard state?.lowercased() != "error" else { return false }
        if let ready { return ready }
        return !(busy ?? false)
    }

    var hasLatestVideo: Bool {
        state?.lowercased() == "ready" && latestAvailable == true
    }
}

struct RecordRequest: Codable, Sendable { let durationMs: Int }

struct RecordResponse: Codable, Equatable, Sendable {
    let accepted: Bool
    let sessionId: String?
    let error: String?
}

struct LatestResponse: Codable, Equatable, Sendable {
    let latestAvailable: Bool
    let sessionId: String?
}

struct GolfSession: Identifiable, Equatable, Sendable {
    let id: String
    let faceVideoURL: URL
    let dtlVideoURL: URL
    let fps: Int
}

struct LocalCapture: Identifiable, Equatable, Sendable {
    let id: String
    let capturedAt: Date
    let faceBytes: Int64
    let dtlBytes: Int64
    let session: GolfSession

    var totalBytes: Int64 { faceBytes + dtlBytes }
}

enum OperatingMode: String, CaseIterable, Codable, Sendable {
    case demo = "Demo"
    case rest = "REST"
}

struct GolfCamSettings: Equatable, Codable, Sendable {
    static let defaultFaceURL = "http://192.0.2.11:8080"
    static let defaultDTLURL = "http://192.0.2.12:8080"

    var operatingMode: OperatingMode = .demo
    var faceURL: String = defaultFaceURL
    var dtlURL: String = defaultDTLURL
    var recordingDurationSeconds: Int = 10

    func url(for role: CameraRole) -> URL? {
        URL(string: role == .face ? faceURL.normalizedCameraURL : dtlURL.normalizedCameraURL)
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

enum CaptureStage: String, Sendable {
    case preparing
    case recording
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
        }
    }
}
