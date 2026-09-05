import AVFoundation
import CoreGraphics
import Foundation

struct LocalVideo: Sendable {
    let id: String
    let url: URL
    let recordingStartedAtSeconds: Double?
    let sourceCameraID: String?
}

struct SwingCandidate: Codable, Equatable, Sendable, Identifiable {
    let startSeconds: Double
    let endSeconds: Double
    let peakMotionSeconds: Double
    let score: Double
    var id: String { "\(startSeconds)-\(endSeconds)-\(peakMotionSeconds)" }
}

struct SwingDetectionResult: Codable, Equatable, Sendable {
    let candidates: [SwingCandidate]
    let sourceDurationSeconds: Double
    let analysisDurationSeconds: Double
    let backend: String
    let framesAnalyzed: Int
    let sourceVideoID: String
    let sourceRecordingStartedAtSeconds: Double?
    let sourceCameraID: String?

    var processingRatio: Double { sourceDurationSeconds > 0 ? analysisDurationSeconds / sourceDurationSeconds : 0 }
}

protocol SwingDetectionEngine: Sendable {
    func analyze(video: LocalVideo) async throws -> SwingDetectionResult
}

struct NormalizedROI: Codable, Equatable, Sendable {
    var x = 0.0
    var y = 0.0
    var width = 1.0
    var height = 1.0
}

struct SwingDetectorParameters: Codable, Equatable, Sendable {
    var analysisWidth = 320
    var analysisFPS = 10.0
    var blurRadius = 2
    var pixelDifferenceThreshold = 20
    var smoothingSeconds = 0.3
    var motionThreshold = 0.015
    var minimumRegionSeconds = 0.5
    var maximumRegionSeconds = 5.0
    var mergeGapSeconds = 0.5
    var scoreSaturation = 0.12
    var roi = NormalizedROI()
}

struct LumaFrame: Sendable {
    let mediaTimeSeconds: Double
    let width: Int
    let height: Int
    let pixels: [UInt8]
}

struct TimedMotionScore: Equatable, Sendable {
    let mediaTimeSeconds: Double
    let rawScore: Double
    let smoothedScore: Double
}

struct MotionSwingDetector: Sendable {
    let parameters: SwingDetectorParameters
    init(parameters: SwingDetectorParameters = SwingDetectorParameters()) { self.parameters = parameters }

    func detect(frames: [LumaFrame]) -> [SwingCandidate] {
        guard frames.count > 1 else { return [] }
        var raw: [(Double, Double)] = []
        for index in 1..<frames.count {
            let previous = frames[index - 1]
            let current = frames[index]
            guard previous.pixels.count == current.pixels.count, !current.pixels.isEmpty else { continue }
            var changed = 0
            for pixel in current.pixels.indices where abs(Int(current.pixels[pixel]) - Int(previous.pixels[pixel])) > parameters.pixelDifferenceThreshold {
                changed += 1
            }
            raw.append((current.mediaTimeSeconds, Double(changed) / Double(current.pixels.count)))
        }
        let windowSize = max(1, Int((parameters.smoothingSeconds * parameters.analysisFPS).rounded()))
        var window: [Double] = []
        let scores = raw.map { time, value -> TimedMotionScore in
            window.append(value)
            if window.count > windowSize { window.removeFirst() }
            return TimedMotionScore(mediaTimeSeconds: time, rawScore: value, smoothedScore: window.reduce(0, +) / Double(window.count))
        }
        return extractCandidates(samples: scores)
    }

    func extractCandidates(samples: [TimedMotionScore]) -> [SwingCandidate] {
        var regions: [[TimedMotionScore]] = []
        for sample in samples {
            if sample.smoothedScore >= parameters.motionThreshold {
                if regions.isEmpty || (regions.last?.last.map { sample.mediaTimeSeconds - $0.mediaTimeSeconds > 1.5 / parameters.analysisFPS } ?? true) {
                    regions.append([])
                }
                regions[regions.count - 1].append(sample)
            }
        }
        var merged: [[TimedMotionScore]] = []
        for region in regions {
            if let last = merged.last?.last, let first = region.first,
               first.mediaTimeSeconds - last.mediaTimeSeconds <= parameters.mergeGapSeconds {
                merged[merged.count - 1].append(contentsOf: region)
            } else { merged.append(region) }
        }
        return merged.compactMap { region in
            guard let first = region.first, let last = region.last else { return nil }
            let duration = last.mediaTimeSeconds - first.mediaTimeSeconds + 1 / parameters.analysisFPS
            guard duration >= parameters.minimumRegionSeconds, duration <= parameters.maximumRegionSeconds,
                  let peak = region.max(by: { $0.smoothedScore < $1.smoothedScore }) else { return nil }
            func rounded(_ value: Double, places: Double) -> Double {
                let scale = pow(10, places); return (value * scale).rounded() / scale
            }
            return SwingCandidate(
                startSeconds: rounded(first.mediaTimeSeconds, places: 3),
                endSeconds: rounded(last.mediaTimeSeconds, places: 3),
                peakMotionSeconds: rounded(peak.mediaTimeSeconds, places: 3),
                score: rounded(min(1, peak.smoothedScore / parameters.scoreSaturation), places: 4)
            )
        }
    }
}

final class AVFoundationSwingDetectionEngine: SwingDetectionEngine, @unchecked Sendable {
    let parameters: SwingDetectorParameters
    init(parameters: SwingDetectorParameters = SwingDetectorParameters()) { self.parameters = parameters }

    func analyze(video: LocalVideo) async throws -> SwingDetectionResult {
        let clock = ContinuousClock.now
        let asset = AVURLAsset(url: video.url)
        let duration = try await asset.load(.duration).seconds
        guard duration.isFinite, duration > 0 else { throw GolfCamError.provisioning("Face-On video has no readable duration.") }
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: parameters.analysisWidth, height: parameters.analysisWidth * 2)
        generator.requestedTimeToleranceBefore = .zero
        generator.requestedTimeToleranceAfter = CMTime(seconds: 0.03, preferredTimescale: 600)
        let count = max(2, Int(floor(duration * parameters.analysisFPS)))
        var frames: [LumaFrame] = []
        for index in 0..<count {
            try Task.checkCancellation()
            let requested = CMTime(seconds: Double(index) / parameters.analysisFPS, preferredTimescale: 600)
            var actual = CMTime.zero
            guard let image = try? generator.copyCGImage(at: requested, actualTime: &actual),
                  let frame = Self.luma(image: image, time: actual.seconds, width: parameters.analysisWidth, roi: parameters.roi) else { continue }
            frames.append(frame)
        }
        let candidates = MotionSwingDetector(parameters: parameters).detect(frames: frames)
        let elapsed = Double(clock.duration(to: .now).components.attoseconds) / 1e18 + Double(clock.duration(to: .now).components.seconds)
        return SwingDetectionResult(
            candidates: candidates, sourceDurationSeconds: duration, analysisDurationSeconds: max(0, elapsed),
            backend: "ios-avfoundation-motion-v1", framesAnalyzed: frames.count, sourceVideoID: video.id,
            sourceRecordingStartedAtSeconds: video.recordingStartedAtSeconds, sourceCameraID: video.sourceCameraID
        )
    }

    private static func luma(image: CGImage, time: Double, width: Int, roi: NormalizedROI) -> LumaFrame? {
        let aspect = Double(image.height) / Double(image.width)
        let height = max(1, Int(Double(width) * aspect))
        var pixels = [UInt8](repeating: 0, count: width * height)
        guard let context = CGContext(data: &pixels, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width,
                                      space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return nil }
        context.interpolationQuality = .low
        context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        let left = min(width - 1, max(0, Int((roi.x * Double(width)).rounded())))
        let top = min(height - 1, max(0, Int((roi.y * Double(height)).rounded())))
        let right = min(width, max(left + 1, Int(((roi.x + roi.width) * Double(width)).rounded())))
        let bottom = min(height, max(top + 1, Int(((roi.y + roi.height) * Double(height)).rounded())))
        var cropped: [UInt8] = []
        cropped.reserveCapacity((right - left) * (bottom - top))
        for row in top..<bottom { cropped.append(contentsOf: pixels[(row * width + left)..<(row * width + right)]) }
        return LumaFrame(mediaTimeSeconds: time, width: right - left, height: bottom - top, pixels: cropped)
    }
}
