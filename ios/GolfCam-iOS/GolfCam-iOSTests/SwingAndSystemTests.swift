import XCTest
@testable import GolfCam_iOS

final class SwingAndSystemTests: XCTestCase {
    func testMembershipRejectsDuplicateAndAssignsExactlyOneOfEachRole() throws {
        var membership = GolfCamSystemMembership()
        try membership.add(GolfCamSystemMember(deviceId: "GC-AAAA", role: nil, baseURL: URL(string: "http://10.0.0.1:8080")!))
        XCTAssertThrowsError(try membership.add(GolfCamSystemMember(deviceId: "GC-AAAA", role: nil, baseURL: URL(string: "http://10.0.0.2:8080")!)))
        try membership.add(GolfCamSystemMember(deviceId: "GC-BBBB", role: nil, baseURL: URL(string: "http://10.0.0.2:8080")!))
        try membership.assign(faceDeviceID: "GC-BBBB")
        XCTAssertTrue(membership.hasValidRoles)
        XCTAssertEqual(membership.roleURLs.face?.host, "10.0.0.2")
        XCTAssertEqual(membership.roleURLs.dtl?.host, "10.0.0.1")
    }

    func testAssignmentFollowsDeviceIdentityInEitherSlot() throws {
        let face = GolfCamSystemMember(deviceId: "GC-AAAA", role: .face, baseURL: URL(string: "http://10.0.0.1:8080")!)
        let dtl = GolfCamSystemMember(deviceId: "GC-BBBB", role: .dtl, baseURL: URL(string: "http://10.0.0.2:8080")!)
        for (first, second) in [(face, dtl), (dtl, face)] {
            var membership = GolfCamSystemMembership(camera1: first, camera2: second)
            try membership.assign(faceDeviceID: dtl.deviceId)
            XCTAssertEqual(membership.roleURLs, CameraURLs(face: dtl.baseURL, dtl: face.baseURL))
            try membership.assign(faceDeviceID: face.deviceId)
            XCTAssertEqual(membership, GolfCamSystemMembership(camera1: first, camera2: second))
        }
    }

    func testInvalidAssignmentsLeaveMembershipIntact() {
        let first = GolfCamSystemMember(deviceId: "GC-AAAA", role: .dtl, baseURL: URL(string: "http://10.0.0.1:8080")!)
        let second = GolfCamSystemMember(deviceId: "GC-BBBB", role: .face, baseURL: URL(string: "http://10.0.0.2:8080")!)
        let pair = GolfCamSystemMembership(camera1: first, camera2: second)
        let cases = [
            (GolfCamSystemMembership(), first.deviceId),
            (GolfCamSystemMembership(camera1: first, camera2: nil), first.deviceId),
            (GolfCamSystemMembership(camera1: nil, camera2: second), second.deviceId),
            (GolfCamSystemMembership(camera1: first, camera2: first), first.deviceId),
            (pair, "GC-UNKNOWN"),
            (pair, "")
        ]
        for (original, faceID) in cases {
            var membership = original
            XCTAssertThrowsError(try membership.assign(faceDeviceID: faceID))
            XCTAssertEqual(membership, original)
        }
    }

    @MainActor
    func testSetupSSIDValidation() {
        XCTAssertEqual(AddGolfCamViewModel.deviceID(forSetupSSID: "GolfCam-Setup-ABCD1234"), "GC-ABCD1234")
        XCTAssertNil(AddGolfCamViewModel.deviceID(forSetupSSID: "Other-ABCD1234"))
        XCTAssertNil(AddGolfCamViewModel.deviceID(forSetupSSID: "GolfCam-Setup-lower"))
    }

    func testTrimPlannerMapsOneAbsoluteWindowIntoBothCameras() throws {
        let candidate = SwingCandidate(startSeconds: 2, endSeconds: 3, peakMotionSeconds: 2.5, score: 0.8)
        let plan = try TwoCameraSwingTrimPlanner().plan(
            candidate: candidate,
            faceOn: CameraRecordingTiming(camera: .face, recordingStartedAtSeconds: 100, sourceDurationSeconds: 10),
            dtl: CameraRecordingTiming(camera: .dtl, recordingStartedAtSeconds: 100.2, sourceDurationSeconds: 10)
        )
        XCTAssertEqual(plan.faceOnTrim.localStartSeconds, 1.5, accuracy: 0.0001)
        XCTAssertEqual(plan.dtlTrim.localStartSeconds, 1.3, accuracy: 0.0001)
        XCTAssertEqual(plan.faceOnTrim.recordingStartedAtSeconds + plan.faceOnTrim.localStartSeconds,
                       plan.dtlTrim.recordingStartedAtSeconds + plan.dtlTrim.localStartSeconds, accuracy: 0.0001)
    }

    func testFirstFrameOriginsReachDetectionTrimAndReopenedSwingWithoutDoubleOffset() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let directory = root.appendingPathComponent("capture")
        let processed = directory.appendingPathComponent("processed")
        try FileManager.default.createDirectory(at: processed, withIntermediateDirectories: true)
        let timing = CaptureTimingMetadata(faceRecordingStartedAtSeconds: nil, dtlRecordingStartedAtSeconds: nil,
                                           faceFirstFrameCapturedAtSeconds: 1_798_303_322.125, dtlFirstFrameCapturedAtSeconds: 1_798_303_322)
        let raw = GolfSession(id: "capture", faceVideoURL: directory.appendingPathComponent("face.mp4"),
                              dtlVideoURL: directory.appendingPathComponent("dtl.mp4"), rawTiming: timing)
        try JSONEncoder().encode(timing).write(to: directory.appendingPathComponent("timing.json"))
        try Data([1]).write(to: raw.faceVideoURL)
        try Data([2]).write(to: raw.dtlVideoURL)

        let workflow = PostStopSwingWorkflow(engine: TestSwingDetector())
        let detection = try await workflow.detectFaceOn(session: raw)
        XCTAssertEqual(detection.sourceRecordingStartedAtSeconds, timing.faceFirstFrameCapturedAtSeconds)
        let candidate = try XCTUnwrap(detection.candidates.first)
        let plan = try TwoCameraSwingTrimPlanner().plan(candidate: candidate,
            faceOn: CameraRecordingTiming(camera: .face, recordingStartedAtSeconds: raw.faceRecordingStartedAtSeconds, sourceDurationSeconds: 10),
            dtl: CameraRecordingTiming(camera: .dtl, recordingStartedAtSeconds: raw.dtlRecordingStartedAtSeconds, sourceDurationSeconds: 10))
        XCTAssertEqual(plan.faceOnTrim.localStartSeconds, 1.5)
        XCTAssertEqual(plan.dtlTrim.localStartSeconds, 1.625)

        func output(_ window: CameraTrimWindow, actual: Double) throws -> TrimmedCameraVideo {
            let url = processed.appendingPathComponent("\(window.camera.rawValue).mp4")
            try Data([3]).write(to: url)
            return TrimmedCameraVideo(camera: window.camera, outputURL: url, requestedLocalStartSeconds: window.localStartSeconds,
                                      requestedLocalEndSeconds: window.localEndSeconds, actualLocalStartSeconds: actual,
                                      actualLocalEndSeconds: actual + 2, outputDurationSeconds: 2)
        }
        let result = try TwoCameraTrimResult(plan: plan, selectedCandidate: candidate,
                                             faceOnOutput: output(plan.faceOnTrim, actual: 1.5),
                                             dtlOutput: output(plan.dtlTrim, actual: 1.640625), processingDurationSeconds: 0)
        let clip = await workflow.trimmedSession(from: result, raw: raw)
        XCTAssertEqual(clip.mediaOffset, -0.015625)
        let saved = SavedSwing(faceFile: clip.faceVideoURL.lastPathComponent, dtlFile: clip.dtlVideoURL.lastPathComponent,
                               faceStart: clip.faceRecordingStartedAtSeconds, dtlStart: clip.dtlRecordingStartedAtSeconds,
                               duration: 2, originalDuration: 10)
        let bank = CaptureBank(root: root)
        try await bank.saveSwing(saved, for: raw)
        let captures = await bank.captures()
        let capture = try XCTUnwrap(captures.first)
        let reopened = try XCTUnwrap(capture.savedSwing?.session(for: capture.session))
        XCTAssertEqual(capture.session.mediaOffset, 0.125)
        XCTAssertEqual(reopened.captureTiming, timing)
        XCTAssertEqual(reopened.mediaOffset, -0.015625)
    }

    func testMotionDetectorExtractsCandidate() {
        let detector = MotionSwingDetector()
        let samples = (0..<12).map { index in
            TimedMotionScore(mediaTimeSeconds: Double(index) / 10, rawScore: 0.03, smoothedScore: 0.03)
        }
        let candidates = detector.extractCandidates(samples: samples)
        XCTAssertEqual(candidates.count, 1)
        XCTAssertEqual(candidates.first?.peakMotionSeconds, 0)
    }
}

private struct TestSwingDetector: SwingDetectionEngine {
    func analyze(video: LocalVideo) async throws -> SwingDetectionResult {
        SwingDetectionResult(candidates: [SwingCandidate(startSeconds: 2, endSeconds: 3, peakMotionSeconds: 2.5, score: 1)],
                             sourceDurationSeconds: 10, analysisDurationSeconds: 0, backend: "test", framesAnalyzed: 0,
                             sourceVideoID: video.id, sourceRecordingStartedAtSeconds: video.recordingStartedAtSeconds,
                             sourceCameraID: video.sourceCameraID)
    }
}
