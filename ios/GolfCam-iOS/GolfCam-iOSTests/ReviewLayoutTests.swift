import SwiftUI
import XCTest
@testable import GolfCam_iOS

final class ReviewLayoutTests: XCTestCase {
    private let session = GolfSession(id: "review", faceVideoURL: URL(fileURLWithPath: "/face.mp4"),
                                      dtlVideoURL: URL(fileURLWithPath: "/dtl.mp4"))

    @MainActor
    func testSmallPhoneReviewAndCandidateScreensCanLayOut() {
        for size in [CGSize(width: 320, height: 568), CGSize(width: 568, height: 320)] {
            for typeSize in [DynamicTypeSize.large, .accessibility3] {
                let review = ReviewView(media: ReviewMedia(raw: session), onDone: {})
                let candidates = PostStopSwingView(detection: nil, review: nil, error: nil, onUse: { _ in },
                                                   onPrevious: {}, onNext: {}, onRetry: {}, onRaw: {}, onDone: {})
                for screen in [AnyView(review), AnyView(candidates)] {
                    let host = UIHostingController(rootView: screen.environment(\.dynamicTypeSize, typeSize))
                    let fitted = host.sizeThatFits(in: size)
                    XCTAssertGreaterThan(fitted.height, 0)
                    XCTAssertLessThanOrEqual(fitted.width, size.width + 1)
                }
            }
        }
    }

    func testFailedSwingExportLeavesBothOriginalsIntact() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let raw = GolfSession(id: "failed-export", faceVideoURL: directory.appendingPathComponent("face.mp4"),
                              dtlVideoURL: directory.appendingPathComponent("dtl.mp4"))
        let faceData = Data("unreadable face video".utf8)
        let dtlData = Data("unreadable DTL video".utf8)
        try faceData.write(to: raw.faceVideoURL)
        try dtlData.write(to: raw.dtlVideoURL)
        let candidate = SwingCandidate(startSeconds: 2, endSeconds: 3, peakMotionSeconds: 2.5, score: 1)
        let plan = try TwoCameraSwingTrimPlanner().plan(candidate: candidate,
            faceOn: CameraRecordingTiming(camera: .face, recordingStartedAtSeconds: 0, sourceDurationSeconds: 5),
            dtl: CameraRecordingTiming(camera: .dtl, recordingStartedAtSeconds: 0, sourceDurationSeconds: 5))
        let preview = PostStopCandidatePreview(captureID: raw.id, candidateIndex: 0, candidate: candidate,
            faceOn: CandidatePreviewSource(url: raw.faceVideoURL, recordingStartedAtSeconds: 0, startSeconds: 2, endSeconds: 3),
            dtl: CandidatePreviewSource(url: raw.dtlVideoURL, recordingStartedAtSeconds: 0, startSeconds: 2, endSeconds: 3),
            canonicalStartSeconds: 2, canonicalEndSeconds: 3, trimPlan: plan)
        do {
            _ = try await PostStopSwingWorkflow().trimCandidate(session: raw, preview: preview)
            XCTFail("Export should fail for unreadable media")
        } catch {
            let processed = directory.appendingPathComponent("processed")
            XCTAssertTrue(try FileManager.default.contentsOfDirectory(atPath: processed.path).isEmpty)
        }
        XCTAssertEqual(try Data(contentsOf: raw.faceVideoURL), faceData)
        XCTAssertEqual(try Data(contentsOf: raw.dtlVideoURL), dtlData)
    }

    @MainActor
    func testReviewSeeksRespectLinkedImpactOffsetsAndFrameRate() {
        let model = ReviewViewModel(session: session)
        model.durations = [.face: 20, .dtl: 20]
        model.impactMarkers = [.face: 3, .dtl: 4]
        model.seek(role: .face, seconds: 5)
        XCTAssertEqual(model.positions[.dtl], 6)
        model.step(1)
        XCTAssertEqual(model.positions[.dtl] ?? 0, 6 + 1.0 / 30, accuracy: 0.0001)
        model.linked = false
        let previous = model.positions[.face]
        model.seek(role: .dtl, seconds: 9)
        XCTAssertEqual(model.positions[.face], previous)
        model.restart()
        XCTAssertEqual(model.positions, [.face: 0, .dtl: 0])
    }
}
