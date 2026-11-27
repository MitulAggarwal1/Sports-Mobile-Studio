import AVFoundation
import Photos
import UIKit

enum ReviewExportMode: Sendable { case original, annotated }

actor ReviewVideoExporter {
    private var activeExports: [URL: AVAssetExportSession] = [:]

    func export(
        session: GolfSession,
        annotations: [VideoAnnotation],
        mode: ReviewExportMode,
        progress: @escaping @Sendable (String) async -> Void
    ) async throws {
        let permission = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard permission == .authorized || permission == .limited else {
            throw DraftError("Photo Library access is required to save videos.")
        }
        let inputs: [(CameraRole, URL)] = [(.face, session.faceVideoURL), (.dtl, session.dtlVideoURL)]
        var temporary: [URL] = []
        defer { temporary.forEach { try? FileManager.default.removeItem(at: $0) } }
        for (index, item) in inputs.enumerated() {
            await progress("\(mode == .annotated ? "Rendering" : "Saving") \(item.0.title) (\(index + 1)/2)")
            let localInput: URL
            if item.1.isFileURL {
                localInput = item.1
            } else {
                localInput = try await downloadTemporary(item.1)
                temporary.append(localInput)
            }
            let source: URL
            if mode == .annotated {
                source = FileManager.default.temporaryDirectory.appending(path: "GolfCam-\(UUID().uuidString).mp4")
                temporary.append(source)
                try await render(input: localInput, output: source, annotations: annotations.filter { $0.role == item.0 })
            } else {
                source = localInput
            }
            try await saveToPhotos(source)
        }
    }

    private func downloadTemporary(_ remoteURL: URL) async throws -> URL {
        let (downloaded, response) = try await URLSession.shared.download(from: remoteURL)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw DraftError("Could not download the video for export.")
        }
        let target = FileManager.default.temporaryDirectory.appending(path: "GolfCam-\(UUID().uuidString).mp4")
        try FileManager.default.moveItem(at: downloaded, to: target)
        return target
    }

    private func saveToPhotos(_ url: URL) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            PHPhotoLibrary.shared().performChanges {
                PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: url)
            } completionHandler: { saved, error in
                if let error { continuation.resume(throwing: error) }
                else if saved { continuation.resume() }
                else { continuation.resume(throwing: DraftError("The video could not be added to Photos.")) }
            }
        }
    }

    private func render(input: URL, output: URL, annotations: [VideoAnnotation]) async throws {
        let asset = AVURLAsset(url: input)
        let duration = try await asset.load(.duration)
        guard let sourceTrack = try await asset.loadTracks(withMediaType: .video).first else {
            throw DraftError("The video has no picture track.")
        }
        let natural = try await sourceTrack.load(.naturalSize)
        let frameRate = try await sourceTrack.load(.nominalFrameRate)
        let composition = AVMutableComposition()
        guard let videoTrack = composition.addMutableTrack(withMediaType: .video, preferredTrackID: kCMPersistentTrackID_Invalid) else {
            throw DraftError("Could not prepare the annotated video.")
        }
        try videoTrack.insertTimeRange(CMTimeRange(start: .zero, duration: duration), of: sourceTrack, at: .zero)
        if let sourceAudio = try await asset.loadTracks(withMediaType: .audio).first,
           let audioTrack = composition.addMutableTrack(withMediaType: .audio, preferredTrackID: kCMPersistentTrackID_Invalid) {
            try audioTrack.insertTimeRange(CMTimeRange(start: .zero, duration: duration), of: sourceAudio, at: .zero)
        }

        let renderSize = CGSize(width: abs(natural.height), height: abs(natural.width))
        let instruction = AVMutableVideoCompositionInstruction()
        instruction.timeRange = CMTimeRange(start: .zero, duration: duration)
        let layerInstruction = AVMutableVideoCompositionLayerInstruction(assetTrack: videoTrack)
        layerInstruction.setTransform(CGAffineTransform(translationX: renderSize.width, y: 0).rotated(by: .pi / 2), at: .zero)
        instruction.layerInstructions = [layerInstruction]

        let videoComposition = AVMutableVideoComposition()
        videoComposition.instructions = [instruction]
        videoComposition.renderSize = renderSize
        videoComposition.frameDuration = CMTime(value: 1, timescale: CMTimeScale(max(1, Int32(frameRate.rounded()))))
        let parent = CALayer(); parent.frame = CGRect(origin: .zero, size: renderSize)
        let videoLayer = CALayer(); videoLayer.frame = parent.frame
        let drawingLayer = annotationLayer(annotations, size: renderSize); drawingLayer.frame = parent.frame
        parent.addSublayer(videoLayer); parent.addSublayer(drawingLayer)
        videoComposition.animationTool = AVVideoCompositionCoreAnimationTool(postProcessingAsVideoLayer: videoLayer, in: parent)

        guard let exporter = AVAssetExportSession(asset: composition, presetName: AVAssetExportPresetHighestQuality) else {
            throw DraftError("Could not create a video exporter.")
        }
        exporter.outputURL = output
        exporter.outputFileType = .mp4
        exporter.shouldOptimizeForNetworkUse = true
        exporter.videoComposition = videoComposition
        activeExports[output] = exporter
        defer { activeExports.removeValue(forKey: output) }
        await withTaskCancellationHandler {
            await withCheckedContinuation { (finished: CheckedContinuation<Void, Never>) in
                guard !Task.isCancelled else { finished.resume(); return }
                exporter.exportAsynchronously { finished.resume() }
            }
        } onCancel: {
            Task { await self.cancelExport(at: output) }
        }
        try Task.checkCancellation()
        switch exporter.status {
        case .completed: return
        case .cancelled: throw CancellationError()
        default: throw exporter.error ?? DraftError("Annotated video export failed.")
        }
    }

    private func cancelExport(at output: URL) {
        activeExports[output]?.cancelExport()
    }

    private func annotationLayer(_ annotations: [VideoAnnotation], size: CGSize) -> CALayer {
        let container = CALayer(); container.frame = CGRect(origin: .zero, size: size)
        for annotation in annotations where annotation.points.count > 1 {
            let points = annotation.points.map { CGPoint(x: $0.x * size.width, y: (1 - $0.y) * size.height) }
            let path = UIBezierPath()
            switch annotation.kind {
            case .freehand:
                path.move(to: points[0]); points.dropFirst().forEach { path.addLine(to: $0) }
            case .line:
                path.move(to: points[0]); path.addLine(to: points.last!)
            case .circle:
                let radius = hypot(points.last!.x - points[0].x, points.last!.y - points[0].y)
                path.append(UIBezierPath(ovalIn: CGRect(x: points[0].x - radius, y: points[0].y - radius, width: radius * 2, height: radius * 2)))
            }
            let shape = CAShapeLayer()
            shape.path = path.cgPath
            shape.fillColor = UIColor.clear.cgColor
            shape.strokeColor = UIColor(red: annotation.color.red, green: annotation.color.green, blue: annotation.color.blue, alpha: annotation.color.alpha).cgColor
            shape.lineWidth = min(size.width, size.height) / 180
            shape.lineCap = .round; shape.lineJoin = .round
            container.addSublayer(shape)
        }
        return container
    }
}
