import XCTest
@testable import GolfCam_iOS

final class ModelAndBankTests: XCTestCase {
    func testLatestResponseAcceptsBothWireFormats() throws {
        for (json, expected) in [
            (#"{"available":true}"#, true),
            (#"{"latestAvailable":true}"#, true),
            (#"{"latestAvailable":false,"available":true}"#, false),
            (#"{"latestAvailable":null,"available":true}"#, true),
            (#"{"available":false}"#, false),
            ("{}", false)
        ] {
            let parsed = try JSONDecoder().decode(LatestResponse.self, from: Data(json.utf8))
            XCTAssertEqual(parsed.latestAvailable, expected)
        }
    }

    func testTimelineMapsBothSignsAndClampsToSamePhysicalInstant() throws {
        let laterDTL = try XCTUnwrap(ReviewTimeline(offset: -0.35, faceDuration: 6.66, dtlDuration: 6.86))
        XCTAssertEqual(laterDTL.pair(from: .face, seconds: 0).face, 0.35)
        XCTAssertEqual(laterDTL.pair(from: .dtl, seconds: 3).face, 3.35)
        XCTAssertEqual(laterDTL.pair(from: .dtl, seconds: 6.86).dtl, 6.31, accuracy: 0.000001)
        let earlierDTL = try XCTUnwrap(ReviewTimeline(offset: 0.35, faceDuration: 6.66, dtlDuration: 6.86))
        XCTAssertEqual(earlierDTL.pair(from: .face, seconds: 0).dtl, 0.35)
        XCTAssertEqual(earlierDTL.pair(from: .face, seconds: 6.66).face, 6.51, accuracy: 0.000001)
        XCTAssertFalse(earlierDTL.needsCorrection(face: 2, dtl: 2.36, frameSeconds: 1 / 60))
        XCTAssertTrue(earlierDTL.needsCorrection(face: 2, dtl: 2.38, frameSeconds: 1 / 60))
        XCTAssertNil(ReviewTimeline(offset: 25, faceDuration: 6.66, dtlDuration: 6.86))
        XCTAssertNil(ReviewTimeline(offset: .nan, faceDuration: 6.66, dtlDuration: 6.86))
    }

    func testFirstFrameStatusDecodingToleratesOldOrMalformedMetadata() throws {
        func status(_ field: String) throws -> StatusResponse {
            let json = #"{"state":"ready","latestAvailable":true,"recordingStartedAt":1798303320.9179807\#(field)}"#
            return try JSONDecoder().decode(StatusResponse.self, from: Data(json.utf8))
        }
        let valid = try status(#","firstFrameCapturedAt":1798303322.185287"#)
        XCTAssertEqual(try XCTUnwrap(valid.firstFrameCapturedAt), 1798303322.185287, accuracy: 0.000001)
        for field in ["", #","firstFrameCapturedAt":null"#, #","firstFrameCapturedAt":"bad""#, #","firstFrameCapturedAt":false"#] {
            let fallback = try status(field)
            XCTAssertTrue(fallback.hasLatestVideo)
            XCTAssertEqual(fallback.recordingStartedAt, valid.recordingStartedAt)
            XCTAssertNil(fallback.firstFrameCapturedAt)
        }
    }

    func testMeasuredFlashPairUsesFirstFramesRegardlessOfPhoneLaunchRange() throws {
        // Recorded FO and DTL /status values. Phone bounds are synthetic.
        var timing = CaptureTimingMetadata(
            faceRecordingStartedAtSeconds: 1798303320.9179807, dtlRecordingStartedAtSeconds: 1798303320.9650927,
            faceFirstFrameCapturedAtSeconds: 1798303322.185287, dtlFirstFrameCapturedAtSeconds: 1798303322.2843158,
            observedOffsetLow: -0.048, observedOffsetHigh: -0.046)
        XCTAssertEqual(try XCTUnwrap(timing.launchOffset), -0.047112, accuracy: 0.000001)
        XCTAssertEqual(try XCTUnwrap(timing.firstFrameOffset), -0.099029, accuracy: 0.000001)
        XCTAssertEqual(timing.selected.source, .firstFrame)
        XCTAssertEqual(timing.selected.face, timing.faceFirstFrameCapturedAtSeconds)
        XCTAssertEqual(timing.selected.dtl, timing.dtlFirstFrameCapturedAtSeconds)

        // Even a wide contradiction with the launch offset cannot veto first frames.
        timing.observedOffsetLow = 0.1
        timing.observedOffsetHigh = 0.8
        let persisted = try JSONDecoder().decode(CaptureTimingMetadata.self, from: JSONEncoder().encode(timing))
        XCTAssertEqual(persisted.selected.source, .firstFrame)
        XCTAssertEqual(try XCTUnwrap(persisted.firstFrameOffset), -0.099029, accuracy: 0.000001)
        XCTAssertEqual(try XCTUnwrap(persisted.launchOffset), -0.047112, accuracy: 0.000001)
    }

    func testInvalidOrPartialFirstFramesFallBackAsAPair() throws {
        let valid = 1_798_303_322.0
        let invalid: [Double?] = [nil, 0, -1, .nan, .infinity, valid * 1000, valid * 1e9]
        for value in invalid {
            let pairs: [(Double?, Double?)] = [(value, valid), (valid, value)]
            for (face, dtl) in pairs {
                let timing = CaptureTimingMetadata(
                    faceRecordingStartedAtSeconds: valid - 1, dtlRecordingStartedAtSeconds: valid - 1.25,
                    faceFirstFrameCapturedAtSeconds: face, dtlFirstFrameCapturedAtSeconds: dtl)
                XCTAssertNil(timing.firstFrameOffset)
                XCTAssertEqual(timing.selected.source, .launch)
                XCTAssertEqual(timing.selected.face, valid - 1)
                XCTAssertEqual(timing.selected.dtl, valid - 1.25)
            }
        }
        let json = #"{"faceRecordingStartedAtSeconds":35,"dtlRecordingStartedAtSeconds":35.25,"faceFirstFrameCapturedAtSeconds":"bad","dtlFirstFrameCapturedAtSeconds":1798303322}"#
        let timing = try JSONDecoder().decode(CaptureTimingMetadata.self, from: Data(json.utf8))
        XCTAssertEqual(timing.selected.source, .launch)
        XCTAssertEqual(timing.selected.dtl, 35.25)
    }

    func testPhoneObservationsRejectConflictingLaunchTimesAndWideIntervals() throws {
        var timing = CaptureTimingMetadata(faceRecordingStartedAtSeconds: 500, dtlRecordingStartedAtSeconds: 400,
                                           faceFirstFrameCapturedAtSeconds: 1_798_303_322,
                                           observedOffsetLow: -0.08, observedOffsetHigh: -0.02)
        XCTAssertEqual(timing.selected.source, .phone)
        XCTAssertEqual(timing.selected.face, 500)
        XCTAssertEqual(try XCTUnwrap(timing.selected.dtl), 500.05, accuracy: 0.000001)
        timing.observedOffsetHigh = 0.8
        XCTAssertEqual(timing.selected.source, .unavailable)
        XCTAssertNil(timing.selected.dtl)
        let missing = try JSONDecoder().decode(CaptureTimingMetadata.self, from: Data("{}".utf8))
        XCTAssertEqual(missing.selected.source, .unavailable)
        XCTAssertNil(missing.launchOffset)
        let legacy = try JSONDecoder().decode(CaptureTimingMetadata.self,
            from: Data(#"{"faceRecordingStartedAtSeconds":35,"dtlRecordingStartedAtSeconds":35.25}"#.utf8))
        XCTAssertEqual(legacy.selected.source, .launch)
        XCTAssertEqual(legacy.launchOffset, -0.25)
        XCTAssertEqual(legacy.selected.dtl, 35.25)
    }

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
        try Data(repeating: 1, count: 10).write(to: partial.appending(path: "face.mp4"))
        let bank = CaptureBank(root: root)
        let undated = await bank.captures()
        XCTAssertEqual(undated.map(\.id), ["complete"])
        XCTAssertNil(undated.first?.session.mediaOffset)
        let legacy = #"{"faceRecordingStartedAtSeconds":100.25,"dtlRecordingStartedAtSeconds":100.4}"#
        try Data(legacy.utf8).write(to: complete.appending(path: "timing.json"))
        let values = await bank.captures()
        XCTAssertEqual(values.map(\.id), ["complete"])
        XCTAssertEqual(values.first?.session.captureTiming?.selected.source, .launch)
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
