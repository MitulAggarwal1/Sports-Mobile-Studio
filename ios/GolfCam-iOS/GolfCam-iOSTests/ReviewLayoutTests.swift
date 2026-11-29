import AVFoundation
import SwiftUI
import XCTest
@testable import GolfCam_iOS

final class ReviewLayoutTests: XCTestCase {
    private let session = GolfSession(id: "review", faceVideoURL: URL(fileURLWithPath: "/face.mp4"),
                                      dtlVideoURL: URL(fileURLWithPath: "/dtl.mp4"))

    func testSwingExportCarriesTheFirstSourceSampleIntoEachClipOrigin() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let raw = GolfSession(id: "export", faceVideoURL: dir.appendingPathComponent("face.mp4"),
                              dtlVideoURL: dir.appendingPathComponent("dtl.mp4"),
                              faceRecordingStartedAtSeconds: 100, dtlRecordingStartedAtSeconds: 100.13)
        try await writeFrames(to: raw.faceVideoURL)
        try FileManager.default.copyItem(at: raw.faceVideoURL, to: raw.dtlVideoURL)
        let candidate = SwingCandidate(startSeconds: 0.34, endSeconds: 0.96, peakMotionSeconds: 0.7, score: 1)
        let plan = try TwoCameraSwingTrimPlanner(preRollSeconds: 0, postRollSeconds: 0).plan(candidate: candidate,
            faceOn: CameraRecordingTiming(camera: .face, recordingStartedAtSeconds: 100, sourceDurationSeconds: 1.5),
            dtl: CameraRecordingTiming(camera: .dtl, recordingStartedAtSeconds: 100.13, sourceDurationSeconds: 1.5))
        let preview = PostStopCandidatePreview(captureID: raw.id, candidateIndex: 0, candidate: candidate,
            faceOn: CandidatePreviewSource(url: raw.faceVideoURL, recordingStartedAtSeconds: 100, startSeconds: 0.34, endSeconds: 0.96),
            dtl: CandidatePreviewSource(url: raw.dtlVideoURL, recordingStartedAtSeconds: 100.13, startSeconds: 0.21, endSeconds: 0.83),
            canonicalStartSeconds: 100.34, canonicalEndSeconds: 100.96, trimPlan: plan)
        let workflow = PostStopSwingWorkflow()
        let result = try await workflow.trimCandidate(session: raw, preview: preview)
        let clip = await workflow.trimmedSession(from: result, raw: raw)
        let facePTS = try await presentationTimes(in: AVURLAsset(url: clip.faceVideoURL))
        let dtlPTS = try await presentationTimes(in: AVURLAsset(url: clip.dtlVideoURL))
        XCTAssertEqual(try XCTUnwrap(clip.faceRecordingStartedAtSeconds) + XCTUnwrap(facePTS.first), 100.4, accuracy: 0.0001)
        XCTAssertEqual(try XCTUnwrap(clip.dtlRecordingStartedAtSeconds) + XCTUnwrap(dtlPTS.first), 100.43, accuracy: 0.0001)
        XCTAssertEqual(try grayValue(in: clip.faceVideoURL, at: XCTUnwrap(facePTS.first)),
                       try grayValue(in: raw.faceVideoURL, at: 0.4), accuracy: 4)
        XCTAssertEqual(try grayValue(in: clip.dtlVideoURL, at: XCTUnwrap(dtlPTS.first)),
                       try grayValue(in: raw.dtlVideoURL, at: 0.3), accuracy: 4)
        XCTAssertEqual(try Data(contentsOf: raw.faceVideoURL), try Data(contentsOf: raw.dtlVideoURL))
    }

    private func grayValue(in url: URL, at seconds: Double) throws -> Double {
        let generator = AVAssetImageGenerator(asset: AVURLAsset(url: url))
        generator.requestedTimeToleranceBefore = .zero
        generator.requestedTimeToleranceAfter = .zero
        let image = try generator.copyCGImage(at: CMTime(seconds: seconds, preferredTimescale: 1_000_000), actualTime: nil)
        let context = try XCTUnwrap(CGContext(data: nil, width: 1, height: 1, bitsPerComponent: 8,
                                              bytesPerRow: 0, space: CGColorSpaceCreateDeviceGray(), bitmapInfo: 0))
        context.draw(image, in: CGRect(x: 0, y: 0, width: 1, height: 1))
        return Double(try XCTUnwrap(context.data).load(as: UInt8.self))
    }

    private func writeFrames(to url: URL) async throws {
        let writer = try AVAssetWriter(outputURL: url, fileType: .mp4)
        let input = AVAssetWriterInput(mediaType: .video, outputSettings: [
            AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: 64, AVVideoHeightKey: 64
        ])
        let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
            kCVPixelBufferWidthKey as String: 64, kCVPixelBufferHeightKey as String: 64
        ])
        writer.add(input)
        guard writer.startWriting() else { throw writer.error ?? CocoaError(.fileWriteUnknown) }
        writer.startSession(atSourceTime: .zero)
        let pool = try XCTUnwrap(adaptor.pixelBufferPool)
        for i in 0..<15 {
            let deadline = Date().addingTimeInterval(5)
            while !input.isReadyForMoreMediaData {
                guard writer.status == .writing, Date() < deadline else { throw writer.error ?? CocoaError(.fileWriteUnknown) }
                try await Task.sleep(for: .milliseconds(5))
            }
            var buffer: CVPixelBuffer?
            XCTAssertEqual(CVPixelBufferPoolCreatePixelBuffer(nil, pool, &buffer), kCVReturnSuccess)
            let frame = try XCTUnwrap(buffer)
            CVPixelBufferLockBaseAddress(frame, [])
            let address = try XCTUnwrap(CVPixelBufferGetBaseAddress(frame))
            let gray = UInt32(i * 12)
            let pixels = address.assumingMemoryBound(to: UInt32.self)
            pixels.initialize(repeating: 0xff00_0000 | gray << 16 | gray << 8 | gray,
                              count: CVPixelBufferGetBytesPerRow(frame) * 64 / 4)
            CVPixelBufferUnlockBaseAddress(frame, [])
            XCTAssertTrue(adaptor.append(frame, withPresentationTime: CMTime(value: Int64(i), timescale: 10)))
        }
        input.markAsFinished()
        await writer.finishWriting()
        guard writer.status == .completed else { throw writer.error ?? CocoaError(.fileWriteUnknown) }
    }

    @MainActor
    func testSmallPhoneReviewAndCandidateScreensCanLayOut() {
        for size in [CGSize(width: 320, height: 568), CGSize(width: 568, height: 320)] {
            for typeSize in [DynamicTypeSize.large, .accessibility3] {
                let review = ReviewView(media: ReviewMedia(raw: session), onDone: {})
                let candidates = PostStopSwingView(detection: nil, review: nil, error: nil, onUse: { _ in },
                                                   onPrevious: {}, onNext: {}, onRetry: {}, onRaw: {}, onDone: {})
                let alignment = CameraAlignmentView(addresses: CameraURLs(), settings: GolfCamSettings())
                for screen in [AnyView(review), AnyView(candidates), AnyView(alignment)] {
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
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let model = ReviewViewModel(session: session, defaults: defaults)
        model.durations = [.face: 20, .dtl: 20]
        model.impactMarkers = [.face: 3, .dtl: 4]
        model.synchronize()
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

    @MainActor
    func testAutomaticTimingAndOptionalCorrectionAcrossSourcesAndReopen() {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("timed-capture")
        let raw = GolfSession(id: "raw", faceVideoURL: directory.appendingPathComponent("face.mp4"),
                              dtlVideoURL: directory.appendingPathComponent("dtl.mp4"),
                              faceRecordingStartedAtSeconds: 100, dtlRecordingStartedAtSeconds: 100.25)
        let clipDir = directory.appendingPathComponent("processed")
        let clip = GolfSession(id: "clip", faceVideoURL: clipDir.appendingPathComponent("face.mp4"),
                               dtlVideoURL: clipDir.appendingPathComponent("dtl.mp4"),
                               faceRecordingStartedAtSeconds: 102, dtlRecordingStartedAtSeconds: 102)
        func open(_ source: GolfSession) -> ReviewViewModel {
            let model = ReviewViewModel(session: source, defaults: defaults)
            model.durations = [.face: 6.66, .dtl: 6.86]
            return model
        }
        let model = open(raw)
        model.restart()
        XCTAssertEqual(model.positions, [.face: 0.25, .dtl: 0])
        model.seek(role: .dtl, seconds: 2)
        XCTAssertEqual(model.positions[.face], 2.25)
        model.impactMarkers = [.face: 3, .dtl: 2.875]
        model.synchronize()
        let swing = open(clip)
        swing.seek(role: .face, seconds: 1)
        XCTAssertEqual(swing.positions[.dtl], 1.125)
        let reopened = open(raw)
        reopened.seek(role: .face, seconds: 3)
        XCTAssertEqual(reopened.positions[.dtl], 2.875)
        reopened.resetCorrection()
        XCTAssertEqual(reopened.positions[.dtl], 2.75)
        XCTAssertNil(open(clip).correction)
    }
}
