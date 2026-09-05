import XCTest
@testable import GolfCam_iOS

final class ModelAndBankTests: XCTestCase {
    func testActualHealthJSONDecodes() throws {
        let json = #"{"apiVersion":"1","hostname":"golfcam1","ok":true,"role":"face"}"#.data(using: .utf8)!
        let value = try JSONDecoder().decode(HealthResponse.self, from: json)
        XCTAssertEqual(value, HealthResponse(apiVersion: "1", hostname: "golfcam1", ok: true, role: .face))
    }

    func testCaptureBankOnlyListsCompletePairs() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let complete = root.appending(path: "complete")
        let partial = root.appending(path: "partial")
        try FileManager.default.createDirectory(at: complete, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: partial, withIntermediateDirectories: true)
        try Data(repeating: 1, count: 10).write(to: complete.appending(path: "face.mp4"))
        try Data(repeating: 2, count: 12).write(to: complete.appending(path: "dtl.mp4"))
        try JSONEncoder().encode(CaptureTimingMetadata(faceRecordingStartedAtSeconds: 100.25, dtlRecordingStartedAtSeconds: 100.4))
            .write(to: complete.appending(path: "timing.json"))
        try Data(repeating: 1, count: 10).write(to: partial.appending(path: "face.mp4"))
        let values = await CaptureBank(root: root).captures()
        XCTAssertEqual(values.map(\.id), ["complete"])
        XCTAssertEqual(values.first?.totalBytes, 22)
        XCTAssertEqual(values.first?.session.faceRecordingStartedAtSeconds, 100.25)
        XCTAssertEqual(values.first?.session.dtlRecordingStartedAtSeconds, 100.4)
    }

    @MainActor
    func testSettingsPreserveManualURLsSeparatelyFromCache() throws {
        let suite = "GolfCamTests-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = SettingsStore(defaults: defaults)
        var settings = GolfCamSettings()
        settings.faceURL = "http://10.0.0.10:8080/"
        try store.save(settings)
        store.cache(CameraURLs(face: URL(string: "http://10.0.0.20:8080"), dtl: nil))
        XCTAssertEqual(store.settings.faceURL, "http://10.0.0.10:8080")
        XCTAssertEqual(store.cachedURLs().face?.host, "10.0.0.20")
    }

    func testCameraConfigDraftPreservesServerFieldsAndUpdatesExposure() throws {
        let recording = CameraRecordingConfig(
            width: 1920, height: 1080, fps: 60, bitrate: 10_000_000,
            sensorMode: "2304:1296:10", shutterUs: nil, denoise: "cdn_off",
            autofocusMode: "manual", minimumValidFileSize: 100_000
        )
        var draft = CameraConfigDraft(config: CameraConfig(recording: recording))
        draft.bitrateMbps = "12.5"
        draft.exposureMode = .manual
        draft.manualShutterUs = "4000"
        let value = try draft.config().recording
        XCTAssertEqual(value.bitrate, 12_500_000)
        XCTAssertEqual(value.shutterUs, 4_000)
        XCTAssertEqual(value.width, 1920)
        XCTAssertEqual(value.denoise, "cdn_off")
    }

    @MainActor
    func testLegacySettingsDecodeWithDefaultPreviewRotations() throws {
        let data = #"{"operatingMode":"REST","faceURL":"http://a","dtlURL":"http://b","recordingDurationSeconds":10}"#.data(using: .utf8)!
        let settings = try JSONDecoder().decode(GolfCamSettings.self, from: data)
        XCTAssertEqual(settings.facePreviewRotation, 90)
        XCTAssertEqual(settings.dtlPreviewRotation, 90)
    }
}
