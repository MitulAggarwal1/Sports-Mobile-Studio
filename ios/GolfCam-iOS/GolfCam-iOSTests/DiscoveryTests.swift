import Foundation
import XCTest
@testable import GolfCam_iOS

final class DiscoveryTests: XCTestCase {
    func testCachedCamerasSucceedWithoutSubnetScan() async {
        let face = URL(string: "http://10.0.0.10:8080")!
        let dtl = URL(string: "http://10.0.0.11:8080")!
        let probe = MockPortProbe(open: [])
        let discovery = CameraDiscovery(
            subnetProvider: MockSubnetProvider(result: .failure(GolfCamError.noWiFi)),
            portProbe: probe,
            client: MockCameraClient(cameras: [face: .face, dtl: .dtl]),
            concurrency: 4
        )
        let result = await discovery.discover(
            cached: CameraURLs(face: face, dtl: dtl),
            configured: CameraURLs(),
            progress: { _ in }
        )
        XCTAssertEqual(Set(result.cameras.keys), Set(CameraRole.allCases))
        XCTAssertEqual(result.scanned, 0)
        let calls = await probe.calls
        XCTAssertEqual(calls, 0)
    }

    func testConfiguredPartialFallsBackToSubnetAndFindsMissingRole() async {
        let face = URL(string: "http://192.168.1.10:8080")!
        let missingConfiguredDTL = URL(string: "http://192.168.1.11:8080")!
        let discoveredDTL = URL(string: "http://192.168.1.22:8080")!
        let probe = MockPortProbe(open: ["192.168.1.22"])
        let discovery = CameraDiscovery(
            subnetProvider: MockSubnetProvider(result: .success(ActiveSubnet(address: 0xC0A8_0164, prefixLength: 24))),
            portProbe: probe,
            client: MockCameraClient(cameras: [face: .face, discoveredDTL: .dtl]),
            concurrency: 16
        )
        let result = await discovery.discover(
            cached: CameraURLs(),
            configured: CameraURLs(face: face, dtl: missingConfiguredDTL),
            progress: { _ in }
        )
        XCTAssertEqual(result.urls.face, face)
        XCTAssertEqual(result.urls.dtl, discoveredDTL)
        XCTAssertEqual(result.urls.previewURL(for: .dtl, mode: .rest)?.absoluteString, "rtsp://192.168.1.22:8554/preview")
        XCTAssertEqual(result.urls.previewURL(for: .face, mode: .rest)?.host, face.host)
        XCTAssertNil(CameraURLs().previewURL(for: .face, mode: .rest))
        XCTAssertGreaterThan(result.scanned, 0)
        XCTAssertEqual(result.portMatches, 1)
    }
    func testDualRecordingAndDownloadedRawPairSurviveSwingSelection() async throws {
        let face = URL(string: "http://10.0.0.10:8080")!
        let dtl = URL(string: "http://10.0.0.11:8080")!
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let bank = CaptureBank(root: root)
        let client = MockCameraClient(cameras: [face: .face, dtl: .dtl])
        let repo = RestCameraRepository(urls: CameraURLs(face: face, dtl: dtl), client: client, captureBank: bank)
        let events = CaptureEvents()
        try await repo.startRecording { await events.append($0) }
        let raw = try await repo.stopRecording { await events.append($0) }
        let stages = await events.stages
        XCTAssertEqual(stages, [.preparing, .recording, .finalizing, .downloading, .ready])
        XCTAssertEqual(raw.faceRecordingStartedAtSeconds, 100)
        XCTAssertEqual(raw.captureTiming?.dtlRecordingStartedAtSeconds, 100.2)
        XCTAssertNil(raw.captureTiming?.firstFrameOffset)
        XCTAssertEqual(raw.dtlRecordingStartedAtSeconds, raw.captureTiming?.selected.dtl)
        let processed = raw.faceVideoURL.deletingLastPathComponent().appendingPathComponent("processed")
        try FileManager.default.createDirectory(at: processed, withIntermediateDirectories: true)
        let saved = SavedSwing(faceFile: "s-face.mp4", dtlFile: "s-dtl.mp4", faceStart: 102, dtlStart: 102,
                               duration: 2.59, originalDuration: 19.69)
        for name in [saved.faceFile, saved.dtlFile] {
            try Data([3]).write(to: processed.appendingPathComponent(name))
        }
        try await bank.saveSwing(saved, for: raw)
        let captures = await bank.captures()
        let capture = try XCTUnwrap(captures.first)
        XCTAssertEqual(capture.savedSwing, saved)
        let clip = try XCTUnwrap(saved.session(for: raw))
        let review = ReviewMedia(raw: capture.session, swing: clip)
        XCTAssertEqual(review.session(showSwing: true).dtlVideoURL.lastPathComponent, saved.dtlFile)
        XCTAssertEqual(review.session(showSwing: false), raw)
        XCTAssertEqual(clip.captureTiming, raw.captureTiming)
        XCTAssertEqual(review.session(showSwing: true).mediaOffset, 0)
        XCTAssertEqual(review.session(showSwing: false).mediaOffset, raw.mediaOffset)
        XCTAssertEqual(try Data(contentsOf: raw.faceVideoURL), Data(repeating: 1, count: 100_001))
        XCTAssertEqual(try Data(contentsOf: raw.dtlVideoURL), Data(repeating: 2, count: 100_001))
        try FileManager.default.removeItem(at: clip.faceVideoURL)
        XCTAssertNil(saved.session(for: raw))
        XCTAssertEqual(ReviewMedia(raw: raw).session(showSwing: true), raw)
    }

    func testReadyFirstFramesOverrideLaunchAndSurviveVideoBankReopen() async throws {
        let face = URL(string: "http://face.invalid")!, dtl = URL(string: "http://dtl.invalid")!
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let bank = CaptureBank(root: root)
        let client = MockCameraClient(cameras: [face: .face, dtl: .dtl],
                                      firstFrames: [.face: 1_798_303_322.125, .dtl: 1_798_303_322])
        let repo = RestCameraRepository(urls: CameraURLs(face: face, dtl: dtl), client: client, captureBank: bank)
        try await repo.startRecording { _ in }
        let raw = try await repo.stopRecording { _ in }
        XCTAssertEqual(raw.captureTiming?.selected.source, .firstFrame)
        XCTAssertEqual(try XCTUnwrap(raw.captureTiming?.launchOffset), -0.2, accuracy: 0.000001)
        XCTAssertNotNil(raw.captureTiming?.observedOffsetLow)
        XCTAssertEqual(raw.mediaOffset, 0.125)
        XCTAssertEqual(raw.faceRecordingStartedAtSeconds, 1_798_303_322.125)
        XCTAssertEqual(raw.dtlRecordingStartedAtSeconds, 1_798_303_322)
        let captures = await CaptureBank(root: root).captures()
        XCTAssertEqual(captures.first?.session, raw)
    }

    func testWaitsForEncoderOutputAndRetainsVideoOnPreviewRestoreWarning() async throws {
        let face = URL(string: "http://face.invalid")!, dtl = URL(string: "http://dtl.invalid")!
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let client = MockCameraClient(cameras: [face: .face, dtl: .dtl], transition: true)
        let bank = CaptureBank(root: root)
        let repo = RestCameraRepository(urls: CameraURLs(face: face, dtl: dtl), client: client, captureBank: bank)
        try await repo.startRecording { _ in }
        let polls = await client.recordingPolls
        XCTAssertEqual(polls, [.face: 2, .dtl: 2])
        let raw = try await repo.stopRecording { _ in }
        XCTAssertTrue(raw.previewWarning?.contains("Face-On: Preview restoration failed") == true)
        let captures = await bank.captures()
        XCTAssertEqual(captures.count, 1)
        XCTAssertNil(captures.first?.session.previewWarning)
        XCTAssertEqual(captures.first?.session.captureTiming, raw.captureTiming)
    }

    func testRawDownloadsSurviveMissingStartsAndUseLateFinalMetadata() async throws {
        let face = URL(string: "http://face.invalid")!, dtl = URL(string: "http://dtl.invalid")!
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let client = MockCameraClient(cameras: [face: .face, dtl: .dtl], lateMetadata: true,
                                      firstFrames: [.face: .nan, .dtl: 1_798_303_322])
        let bank = CaptureBank(root: root)
        let repo = RestCameraRepository(urls: CameraURLs(face: face, dtl: dtl), client: client, captureBank: bank)
        let events = CaptureEvents()
        try await repo.startRecording { await events.append($0) }
        let raw = try await repo.stopRecording { await events.append($0) }
        let stages = await events.stages
        XCTAssertEqual(stages, [.preparing, .recording, .finalizing, .downloading, .ready])
        XCTAssertEqual(raw.faceRecordingStartedAtSeconds, 100)
        XCTAssertNil(raw.dtlRecordingStartedAtSeconds)
        XCTAssertNil(raw.captureTiming?.faceFirstFrameCapturedAtSeconds)
        XCTAssertEqual(raw.captureTiming?.dtlFirstFrameCapturedAtSeconds, 1_798_303_322)
        XCTAssertEqual(raw.captureTiming?.selected.source, .unavailable)
        XCTAssertNil(raw.mediaOffset)
        let captures = await bank.captures()
        XCTAssertEqual(captures.first?.session, raw)
    }
}

private actor CaptureEvents {
    private(set) var stages: [CaptureStage] = []
    func append(_ stage: CaptureStage) { stages.append(stage) }
}

private struct MockSubnetProvider: ActiveSubnetProviding {
    let result: Result<ActiveSubnet, GolfCamError>
    func activeWiFiSubnet() throws -> ActiveSubnet { try result.get() }
}

private actor MockPortProbe: PortProbing {
    let open: Set<String>
    private(set) var calls = 0
    init(open: Set<String>) { self.open = open }
    func isOpen(host: String, port: UInt16) async -> Bool {
        calls += 1
        return port == 8080 && open.contains(host)
    }
}

private actor MockCameraClient: CameraHTTPClient {
    private var recording: Set<URL> = []
    let lateMetadata: Bool
    let firstFrames: [CameraRole: Double]
    let transition: Bool
    private(set) var recordingPolls: [CameraRole: Int] = [:]
    init(cameras: [URL: CameraRole], lateMetadata: Bool = false, firstFrames: [CameraRole: Double] = [:], transition: Bool = false) {
        self.cameras = cameras
        self.lateMetadata = lateMetadata
        self.firstFrames = firstFrames
        self.transition = transition
    }
    let cameras: [URL: CameraRole]

    func health(at baseURL: URL) async throws -> HealthResponse {
        guard let role = cameras[baseURL] else { throw URLError(.cannotConnectToHost) }
        return HealthResponse(apiVersion: "1", hostname: role == .face ? "golfcam1" : "golfcam2", ok: true, role: role)
    }

    func status(at baseURL: URL) async throws -> HTTPResult<StatusResponse> {
        guard let role = cameras[baseURL] else { throw URLError(.cannotConnectToHost) }
        let active = recording.contains(baseURL)
        if active { recordingPolls[role, default: 0] += 1 }
        let stamp: Double? = lateMetadata ? (!active && role == .face ? 100 : nil) : (active ? (role == .face ? 100 : 100.2) : nil)
        return HTTPResult(statusCode: 200, value: StatusResponse(role: role, state: active ? "recording" : "ready",
                          latestAvailable: !active, error: nil, message: nil, ready: !active, busy: active,
                          recordingStartedAt: stamp, firstFrameCapturedAt: active ? nil : firstFrames[role],
                          recordingActive: transition ? active && recordingPolls[role] == 2 : nil,
                          previewError: transition && !active && role == .face ? "Preview restoration failed" : nil))
    }

    func startRecording(at baseURL: URL) async throws -> HTTPResult<RecordResponse> {
        recording.insert(baseURL)
        return HTTPResult(statusCode: 202, value: RecordResponse(accepted: true, sessionId: "test", error: nil))
    }

    func stopRecording(at baseURL: URL) async throws -> HTTPResult<RecordResponse> {
        recording.remove(baseURL)
        return HTTPResult(statusCode: transition ? 200 : 202, value: RecordResponse(accepted: true, sessionId: "test", error: nil))
    }

    func latest(at baseURL: URL) async throws -> HTTPResult<LatestResponse> {
        HTTPResult(statusCode: 200, value: LatestResponse(latestAvailable: true, sessionId: "test"))
    }

    func reset(at baseURL: URL) async throws {}

    func downloadLatest(from baseURL: URL, to partURL: URL, role: CameraRole) async throws -> Int64 {
        let data = Data(repeating: role == .face ? 1 : 2, count: 100_001)
        try data.write(to: partURL)
        return Int64(data.count)
    }
}
