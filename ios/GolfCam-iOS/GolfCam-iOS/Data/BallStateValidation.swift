import AVFoundation
import CoreGraphics
import Foundation

enum BallShotClassification: String, Codable, Sendable { case realShot, practiceSwing, unknown }
struct BallObservation: Codable, Equatable, Sendable {
    let visible: Bool
    let confidence: Double
    let centerX: Double?
    let centerY: Double?
    let size: Double?
}
struct BallStateValidationResult: Codable, Equatable, Sendable {
    let classification: BallShotClassification
    let confidence: Double
    let ballBefore: BallObservation
    let ballAfter: BallObservation
    let displacementPixels: Double?
    let framesExamined: Int
    let processingDurationSeconds: Double
    let reason: String
}
struct CombinedBallStateValidationResult: Codable, Equatable, Sendable {
    let faceOn: BallStateValidationResult
    let dtl: BallStateValidationResult?
    let classification: BallShotClassification
    let confidence: Double
    let conflict: Bool
    let reason: String
}
struct BallValidatorConfiguration: Codable, Sendable {
    var roi = NormalizedROI(x: 0.2, y: 0.55, width: 0.6, height: 0.4)
    var analysisWidth = 320
    var samplesPerWindow = 5
    var minimumLuma: UInt8 = 155
    var minimumBlobPixels = 2
    var maximumBlobPixels = 90
    var minimumVisibilityFraction = 0.6
    var maximumPositionJitterPixels = 7.0
    var realShotDisplacementPixels = 12.0
}

final class AVFoundationBallStateValidator: @unchecked Sendable {
    func validate(url: URL, candidate: SwingCandidate, configuration: BallValidatorConfiguration = BallValidatorConfiguration()) async throws -> BallStateValidationResult {
        let began = Date()
        let asset = AVURLAsset(url: url)
        let duration = try await asset.load(.duration).seconds
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: configuration.analysisWidth, height: configuration.analysisWidth * 2)
        let beforeTimes = samples(from: candidate.startSeconds - 0.8, through: candidate.startSeconds - 0.2, duration: duration, count: configuration.samplesPerWindow)
        let afterTimes = samples(from: candidate.endSeconds + 0.2, through: candidate.endSeconds + 0.8, duration: duration, count: configuration.samplesPerWindow)
        let before = observations(times: beforeTimes, generator: generator, configuration: configuration)
        let after = observations(times: afterTimes, generator: generator, configuration: configuration)
        let beforeAggregate = aggregate(before, configuration: configuration)
        let afterAggregate = aggregate(after, configuration: configuration)
        let displacement: Double?
        if let bx = beforeAggregate.centerX, let by = beforeAggregate.centerY,
           let ax = afterAggregate.centerX, let ay = afterAggregate.centerY {
            displacement = hypot(ax - bx, ay - by)
        } else { displacement = nil }
        let classification: BallShotClassification
        let reason: String
        if beforeAggregate.visible && !afterAggregate.visible {
            classification = .realShot; reason = "Ball was stable before the candidate and absent afterward."
        } else if beforeAggregate.visible && afterAggregate.visible, (displacement ?? 0) >= configuration.realShotDisplacementPixels {
            classification = .realShot; reason = "Ball position changed after the candidate."
        } else if beforeAggregate.visible && afterAggregate.visible {
            classification = .practiceSwing; reason = "Ball remained in a stable position."
        } else {
            classification = .unknown; reason = "The ball was not detected consistently before the candidate."
        }
        return BallStateValidationResult(classification: classification,
                                         confidence: min(1, max(beforeAggregate.confidence, afterAggregate.confidence)),
                                         ballBefore: beforeAggregate, ballAfter: afterAggregate, displacementPixels: displacement,
                                         framesExamined: before.count + after.count, processingDurationSeconds: Date().timeIntervalSince(began), reason: reason)
    }

    func validatePair(source: SwingLabSource, candidate: SwingCandidate) async throws -> CombinedBallStateValidationResult {
        async let face = validate(url: URL(fileURLWithPath: source.facePath), candidate: candidate)
        let dtlCandidate: SwingCandidate?
        if let faceStart = source.faceRecordingStartedAtSeconds, let dtlStart = source.dtlRecordingStartedAtSeconds {
            dtlCandidate = SwingCandidate(startSeconds: candidate.startSeconds + faceStart - dtlStart,
                                          endSeconds: candidate.endSeconds + faceStart - dtlStart,
                                          peakMotionSeconds: candidate.peakMotionSeconds + faceStart - dtlStart, score: candidate.score)
        } else { dtlCandidate = nil }
        let faceResult = try await face
        guard let dtlPath = source.dtlPath, let dtlCandidate else {
            return CombinedBallStateValidationResult(faceOn: faceResult, dtl: nil, classification: faceResult.classification,
                                                     confidence: faceResult.confidence, conflict: false, reason: "Face-On evidence; DTL unavailable.")
        }
        let dtlResult = try await validate(url: URL(fileURLWithPath: dtlPath), candidate: dtlCandidate)
        if faceResult.classification == .unknown { return CombinedBallStateValidationResult(faceOn: faceResult, dtl: dtlResult, classification: dtlResult.classification, confidence: dtlResult.confidence, conflict: false, reason: "DTL evidence; Face-On unavailable.") }
        if dtlResult.classification == .unknown { return CombinedBallStateValidationResult(faceOn: faceResult, dtl: dtlResult, classification: faceResult.classification, confidence: faceResult.confidence, conflict: false, reason: "Face-On evidence; DTL unavailable.") }
        if faceResult.classification == dtlResult.classification {
            return CombinedBallStateValidationResult(faceOn: faceResult, dtl: dtlResult, classification: faceResult.classification,
                                                     confidence: min(1, max(faceResult.confidence, dtlResult.confidence) + 0.1), conflict: false,
                                                     reason: "Face-On and DTL evidence agree.")
        }
        return CombinedBallStateValidationResult(faceOn: faceResult, dtl: dtlResult, classification: .realShot,
                                                 confidence: faceResult.classification == .realShot ? faceResult.confidence : dtlResult.confidence,
                                                 conflict: true, reason: "The views disagree; real-shot evidence is retained for review.")
    }

    private func samples(from: Double, through: Double, duration: Double, count: Int) -> [Double] {
        let low = min(duration, max(0, from)), high = min(duration, max(0, through))
        guard count > 1, high > low else { return [low] }
        return (0..<count).map { low + (high - low) * Double($0) / Double(count - 1) }
    }

    private func observations(times: [Double], generator: AVAssetImageGenerator, configuration: BallValidatorConfiguration) -> [BallObservation] {
        times.map { time in
            var actual = CMTime.zero
            guard let image = try? generator.copyCGImage(at: CMTime(seconds: time, preferredTimescale: 600), actualTime: &actual) else {
                return BallObservation(visible: false, confidence: 0, centerX: nil, centerY: nil, size: nil)
            }
            return observation(image, configuration: configuration)
        }
    }

    private func observation(_ image: CGImage, configuration: BallValidatorConfiguration) -> BallObservation {
        let width = configuration.analysisWidth, height = max(1, Int(Double(width) * Double(image.height) / Double(image.width)))
        var pixels = [UInt8](repeating: 0, count: width * height)
        guard let context = CGContext(data: &pixels, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width,
                                      space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue) else {
            return BallObservation(visible: false, confidence: 0, centerX: nil, centerY: nil, size: nil)
        }
        context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        let left = Int(configuration.roi.x * Double(width)), right = Int((configuration.roi.x + configuration.roi.width) * Double(width))
        let top = Int(configuration.roi.y * Double(height)), bottom = Int((configuration.roi.y + configuration.roi.height) * Double(height))
        var points: [(Int, Int)] = []
        for y in max(0, top)..<min(height, bottom) {
            for x in max(0, left)..<min(width, right) where pixels[y * width + x] >= configuration.minimumLuma { points.append((x, y)) }
        }
        guard points.count >= configuration.minimumBlobPixels, points.count <= configuration.maximumBlobPixels else {
            return BallObservation(visible: false, confidence: 0, centerX: nil, centerY: nil, size: nil)
        }
        let x = points.reduce(0) { $0 + $1.0 }, y = points.reduce(0) { $0 + $1.1 }
        return BallObservation(visible: true, confidence: min(1, Double(points.count) / Double(configuration.maximumBlobPixels)),
                               centerX: Double(x) / Double(points.count), centerY: Double(y) / Double(points.count), size: Double(points.count))
    }

    private func aggregate(_ values: [BallObservation], configuration: BallValidatorConfiguration) -> BallObservation {
        let visible = values.filter(\.visible)
        guard Double(visible.count) / Double(max(1, values.count)) >= configuration.minimumVisibilityFraction else {
            return BallObservation(visible: false, confidence: 1 - Double(visible.count) / Double(max(1, values.count)), centerX: nil, centerY: nil, size: nil)
        }
        return BallObservation(visible: true, confidence: Double(visible.count) / Double(values.count),
                               centerX: visible.compactMap(\.centerX).reduce(0, +) / Double(visible.count),
                               centerY: visible.compactMap(\.centerY).reduce(0, +) / Double(visible.count),
                               size: visible.compactMap(\.size).reduce(0, +) / Double(visible.count))
    }
}
