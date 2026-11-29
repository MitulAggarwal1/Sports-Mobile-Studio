import AVFoundation
import Foundation

struct CanonicalSwingWindow: Equatable, Sendable {
    let absoluteStartSeconds: Double
    let absoluteEndSeconds: Double
    let candidate: SwingCandidate
    let preRollSeconds: Double
    let postRollSeconds: Double
}

struct CameraTrimWindow: Equatable, Sendable {
    let camera: CameraRole
    let recordingStartedAtSeconds: Double
    let sourceDurationSeconds: Double
    let localStartSeconds: Double
    let localEndSeconds: Double
    let clampedAtStart: Bool
    let clampedAtEnd: Bool
    var durationSeconds: Double { localEndSeconds - localStartSeconds }
}

struct TwoCameraTrimPlan: Equatable, Sendable {
    let canonicalWindow: CanonicalSwingWindow
    let faceOnTrim: CameraTrimWindow
    let dtlTrim: CameraTrimWindow
    var synchronizationOffsetSeconds: Double { faceOnTrim.recordingStartedAtSeconds - dtlTrim.recordingStartedAtSeconds }
}

struct CameraRecordingTiming: Sendable {
    let camera: CameraRole
    let recordingStartedAtSeconds: Double?
    let sourceDurationSeconds: Double
}

struct TwoCameraSwingTrimPlanner: Sendable {
    let preRollSeconds: Double
    let postRollSeconds: Double
    init(preRollSeconds: Double = 0.5, postRollSeconds: Double = 0.8) {
        self.preRollSeconds = preRollSeconds
        self.postRollSeconds = postRollSeconds
    }

    func plan(candidate: SwingCandidate, faceOn: CameraRecordingTiming, dtl: CameraRecordingTiming) throws -> TwoCameraTrimPlan {
        guard candidate.startSeconds.isFinite, candidate.endSeconds.isFinite,
              candidate.startSeconds >= 0, candidate.endSeconds > candidate.startSeconds else {
            throw GolfCamError.provisioning("Selected swing candidate has an invalid time range.")
        }
        guard let faceStart = faceOn.recordingStartedAtSeconds else { throw GolfCamError.missingTiming("Face-On") }
        guard let dtlStart = dtl.recordingStartedAtSeconds else { throw GolfCamError.missingTiming("DTL") }
        let canonical = CanonicalSwingWindow(
            absoluteStartSeconds: faceStart + candidate.startSeconds - preRollSeconds,
            absoluteEndSeconds: faceStart + candidate.endSeconds + postRollSeconds,
            candidate: candidate, preRollSeconds: preRollSeconds, postRollSeconds: postRollSeconds
        )
        return TwoCameraTrimPlan(
            canonicalWindow: canonical,
            faceOnTrim: try window(timing: faceOn, start: faceStart, canonical: canonical),
            dtlTrim: try window(timing: dtl, start: dtlStart, canonical: canonical)
        )
    }

    private func window(timing: CameraRecordingTiming, start: Double, canonical: CanonicalSwingWindow) throws -> CameraTrimWindow {
        guard start.isFinite, timing.sourceDurationSeconds.isFinite, timing.sourceDurationSeconds > 0 else {
            throw GolfCamError.provisioning("\(timing.camera.title) recording timing is invalid.")
        }
        let requestedStart = canonical.absoluteStartSeconds - start
        let requestedEnd = canonical.absoluteEndSeconds - start
        let localStart = max(0, requestedStart)
        let localEnd = min(timing.sourceDurationSeconds, requestedEnd)
        guard localEnd > localStart else { throw GolfCamError.provisioning("Swing window does not overlap the \(timing.camera.title) recording.") }
        return CameraTrimWindow(camera: timing.camera, recordingStartedAtSeconds: start,
                                sourceDurationSeconds: timing.sourceDurationSeconds, localStartSeconds: localStart,
                                localEndSeconds: localEnd, clampedAtStart: localStart != requestedStart, clampedAtEnd: localEnd != requestedEnd)
    }
}

struct CandidatePreviewSource: Equatable, Sendable {
    let url: URL
    let recordingStartedAtSeconds: Double
    let startSeconds: Double
    let endSeconds: Double
}

struct PostStopCandidatePreview: Identifiable, Equatable, Sendable {
    let captureID: String
    let candidateIndex: Int
    let candidate: SwingCandidate
    let faceOn: CandidatePreviewSource
    let dtl: CandidatePreviewSource
    let canonicalStartSeconds: Double
    let canonicalEndSeconds: Double
    let trimPlan: TwoCameraTrimPlan
    var id: String { "\(captureID)|\(candidateIndex)|\(canonicalStartSeconds)|\(canonicalEndSeconds)" }
}

struct PostStopCandidateReview: Equatable, Sendable {
    let captureID: String
    let items: [PostStopCandidatePreview]
    var currentIndex = 0
    var current: PostStopCandidatePreview? { items.indices.contains(currentIndex) ? items[currentIndex] : nil }
    var hasPrevious: Bool { currentIndex > 0 }
    var hasNext: Bool { currentIndex < items.count - 1 }
}

struct TrimmedCameraVideo: Equatable, Sendable {
    let camera: CameraRole
    let outputURL: URL
    let requestedLocalStartSeconds: Double
    let requestedLocalEndSeconds: Double
    let actualLocalStartSeconds: Double
    let actualLocalEndSeconds: Double
    let outputDurationSeconds: Double
}

struct TwoCameraTrimResult: Equatable, Sendable {
    let plan: TwoCameraTrimPlan
    let selectedCandidate: SwingCandidate
    let faceOnOutput: TrimmedCameraVideo
    let dtlOutput: TrimmedCameraVideo
    let processingDurationSeconds: Double
}

actor PostStopSwingWorkflow {
    private let engine: any SwingDetectionEngine
    private let planner: TwoCameraSwingTrimPlanner
    init(engine: any SwingDetectionEngine = AVFoundationSwingDetectionEngine(), planner: TwoCameraSwingTrimPlanner = TwoCameraSwingTrimPlanner()) {
        self.engine = engine
        self.planner = planner
    }

    func detectFaceOn(session: GolfSession, faceCameraID: String? = nil) async throws -> SwingDetectionResult {
        try await engine.analyze(video: LocalVideo(id: session.id, url: session.faceVideoURL,
                                                   recordingStartedAtSeconds: session.faceRecordingStartedAtSeconds,
                                                   sourceCameraID: faceCameraID))
    }

    func prepareCandidateReview(session: GolfSession, detection: SwingDetectionResult) async throws -> PostStopCandidateReview {
        let faceDuration = try await AVURLAsset(url: session.faceVideoURL).load(.duration).seconds
        let dtlDuration = try await AVURLAsset(url: session.dtlVideoURL).load(.duration).seconds
        let faceTiming = CameraRecordingTiming(camera: .face, recordingStartedAtSeconds: session.faceRecordingStartedAtSeconds, sourceDurationSeconds: faceDuration)
        let dtlTiming = CameraRecordingTiming(camera: .dtl, recordingStartedAtSeconds: session.dtlRecordingStartedAtSeconds, sourceDurationSeconds: dtlDuration)
        let items = try detection.candidates.enumerated().map { index, candidate in
            let plan = try planner.plan(candidate: candidate, faceOn: faceTiming, dtl: dtlTiming)
            let commonStart = max(plan.faceOnTrim.recordingStartedAtSeconds + plan.faceOnTrim.localStartSeconds,
                                  plan.dtlTrim.recordingStartedAtSeconds + plan.dtlTrim.localStartSeconds)
            let commonEnd = min(plan.faceOnTrim.recordingStartedAtSeconds + plan.faceOnTrim.localEndSeconds,
                                plan.dtlTrim.recordingStartedAtSeconds + plan.dtlTrim.localEndSeconds)
            guard commonEnd > commonStart else { throw GolfCamError.provisioning("Candidate preview does not overlap both recordings.") }
            return PostStopCandidatePreview(
                captureID: session.id, candidateIndex: index, candidate: candidate,
                faceOn: CandidatePreviewSource(url: session.faceVideoURL, recordingStartedAtSeconds: plan.faceOnTrim.recordingStartedAtSeconds,
                                               startSeconds: commonStart - plan.faceOnTrim.recordingStartedAtSeconds,
                                               endSeconds: commonEnd - plan.faceOnTrim.recordingStartedAtSeconds),
                dtl: CandidatePreviewSource(url: session.dtlVideoURL, recordingStartedAtSeconds: plan.dtlTrim.recordingStartedAtSeconds,
                                            startSeconds: commonStart - plan.dtlTrim.recordingStartedAtSeconds,
                                            endSeconds: commonEnd - plan.dtlTrim.recordingStartedAtSeconds),
                canonicalStartSeconds: commonStart, canonicalEndSeconds: commonEnd, trimPlan: plan
            )
        }
        return PostStopCandidateReview(captureID: session.id, items: items)
    }

    func trimCandidate(session: GolfSession, preview: PostStopCandidatePreview) async throws -> TwoCameraTrimResult {
        let began = Date()
        let processed = session.faceVideoURL.deletingLastPathComponent().appending(path: "processed", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: processed, withIntermediateDirectories: true)
        let stem = "candidate-\(preview.candidateIndex + 1)-\(UUID().uuidString.prefix(8))"
        let facePart = processed.appending(path: "\(stem)-face.part.mp4")
        let dtlPart = processed.appending(path: "\(stem)-dtl.part.mp4")
        let faceFinal = processed.appending(path: "\(stem)-face.mp4")
        let dtlFinal = processed.appending(path: "\(stem)-dtl.mp4")
        do {
            async let face = Self.trim(role: .face, input: session.faceVideoURL, output: facePart, window: preview.trimPlan.faceOnTrim)
            async let dtl = Self.trim(role: .dtl, input: session.dtlVideoURL, output: dtlPart, window: preview.trimPlan.dtlTrim)
            var (faceResult, dtlResult) = try await (face, dtl)
            try FileManager.default.moveItem(at: facePart, to: faceFinal)
            do { try FileManager.default.moveItem(at: dtlPart, to: dtlFinal) }
            catch { try? FileManager.default.removeItem(at: faceFinal); throw error }
            faceResult = TrimmedCameraVideo(camera: .face, outputURL: faceFinal,
                                            requestedLocalStartSeconds: faceResult.requestedLocalStartSeconds, requestedLocalEndSeconds: faceResult.requestedLocalEndSeconds,
                                            actualLocalStartSeconds: faceResult.actualLocalStartSeconds, actualLocalEndSeconds: faceResult.actualLocalEndSeconds,
                                            outputDurationSeconds: faceResult.outputDurationSeconds)
            dtlResult = TrimmedCameraVideo(camera: .dtl, outputURL: dtlFinal,
                                           requestedLocalStartSeconds: dtlResult.requestedLocalStartSeconds, requestedLocalEndSeconds: dtlResult.requestedLocalEndSeconds,
                                           actualLocalStartSeconds: dtlResult.actualLocalStartSeconds, actualLocalEndSeconds: dtlResult.actualLocalEndSeconds,
                                           outputDurationSeconds: dtlResult.outputDurationSeconds)
            return TwoCameraTrimResult(plan: preview.trimPlan, selectedCandidate: preview.candidate, faceOnOutput: faceResult,
                                       dtlOutput: dtlResult, processingDurationSeconds: Date().timeIntervalSince(began))
        } catch {
            for url in [facePart, dtlPart, faceFinal, dtlFinal] { try? FileManager.default.removeItem(at: url) }
            throw error
        }
    }

    func trimmedSession(from result: TwoCameraTrimResult, raw: GolfSession) -> GolfSession {
        GolfSession(id: "\(result.plan.canonicalWindow.candidate.startSeconds)-trimmed",
                    faceVideoURL: result.faceOnOutput.outputURL, dtlVideoURL: result.dtlOutput.outputURL,
                    faceRecordingStartedAtSeconds: result.plan.faceOnTrim.recordingStartedAtSeconds + result.faceOnOutput.actualLocalStartSeconds,
                    dtlRecordingStartedAtSeconds: result.plan.dtlTrim.recordingStartedAtSeconds + result.dtlOutput.actualLocalStartSeconds,
                    captureTiming: raw.captureTiming)
    }

    private static func trim(role: CameraRole, input: URL, output: URL, window: CameraTrimWindow) async throws -> TrimmedCameraVideo {
        let asset = AVURLAsset(url: input)
        guard let exporter = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetHighestQuality) else {
            throw GolfCamError.saving(role: role, message: "This video cannot be exported.")
        }
        exporter.outputURL = output
        exporter.outputFileType = .mp4
        exporter.shouldOptimizeForNetworkUse = false
        let videoFrames = try await presentationTimes(in: asset)
        // Subtracting Unix timestamps can lose a fraction of a microsecond at a frame boundary.
        guard let first = videoFrames.first(where: { $0 >= window.localStartSeconds - 0.000001 && $0 < window.localEndSeconds }) else {
            throw GolfCamError.saving(role: role, message: "No source frame in the selected window.")
        }
        exporter.timeRange = CMTimeRange(start: CMTime(seconds: first, preferredTimescale: 1_000_000),
                                         end: CMTime(seconds: window.localEndSeconds, preferredTimescale: 1_000_000))
        if let track = try await asset.loadTracks(withMediaType: .video).first {
            let naturalSize = try await track.load(.naturalSize)
            let preferredTransform = try await track.load(.preferredTransform)
            let transformed = CGRect(origin: .zero, size: naturalSize).applying(preferredTransform)
            let composition = AVMutableVideoComposition()
            composition.renderSize = CGSize(width: abs(transformed.width), height: abs(transformed.height))
            let nominalRate = try await track.load(.nominalFrameRate)
            if nominalRate.isFinite && nominalRate > 0 {
                composition.frameDuration = CMTime(seconds: 1 / Double(nominalRate), preferredTimescale: 1_000_000)
            } else {
                composition.frameDuration = CMTime(value: 1, timescale: 30)
            }
            let instruction = AVMutableVideoCompositionInstruction()
            instruction.timeRange = try await track.load(.timeRange)
            let layer = AVMutableVideoCompositionLayerInstruction(assetTrack: track)
            layer.setTransform(preferredTransform.translatedBy(x: -transformed.minX, y: -transformed.minY), at: .zero)
            instruction.layerInstructions = [layer]
            composition.instructions = [instruction]
            exporter.videoComposition = composition
        }
        await exporter.export()
        guard exporter.status == .completed else { throw exporter.error ?? GolfCamError.saving(role: role, message: "Video export failed.") }
        let exported = AVURLAsset(url: output)
        let duration = try await exported.load(.duration).seconds
        guard let outputFirst = try await presentationTimes(in: exported).first else {
            throw GolfCamError.saving(role: role, message: "Export contains no video frames.")
        }
        let origin = first - outputFirst
        return TrimmedCameraVideo(camera: role, outputURL: output,
                                  requestedLocalStartSeconds: window.localStartSeconds, requestedLocalEndSeconds: window.localEndSeconds,
                                  actualLocalStartSeconds: origin, actualLocalEndSeconds: origin + duration,
                                  outputDurationSeconds: duration)
    }
}

// Keep the original PTS cadence, including variable intervals and reordered H.264 packets.
func presentationTimes(in asset: AVAsset) async throws -> [Double] {
    guard let track = try await asset.loadTracks(withMediaType: .video).first else { return [] }
    let reader = try AVAssetReader(asset: asset)
    let output = AVAssetReaderTrackOutput(track: track, outputSettings: nil)
    output.alwaysCopiesSampleData = false
    guard reader.canAdd(output) else { throw CocoaError(.fileReadCorruptFile) }
    reader.add(output)
    guard reader.startReading() else { throw reader.error ?? CocoaError(.fileReadCorruptFile) }
    var times: [Double] = []
    while let buffer = output.copyNextSampleBuffer() {
        try Task.checkCancellation()
        let flags = CMSampleBufferGetSampleAttachmentsArray(buffer, createIfNecessary: false) as? [[String: Any]]
        if flags?.first?[kCMSampleAttachmentKey_DoNotDisplay as String] as? Bool == true { continue }
        let pts = CMSampleBufferGetPresentationTimeStamp(buffer).seconds
        if pts.isFinite && pts >= 0 { times.append(pts) }
    }
    guard reader.status == .completed else { throw reader.error ?? CocoaError(.fileReadCorruptFile) }
    return times.sorted()
}
