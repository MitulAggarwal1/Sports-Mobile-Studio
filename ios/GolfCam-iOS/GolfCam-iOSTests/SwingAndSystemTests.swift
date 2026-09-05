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
