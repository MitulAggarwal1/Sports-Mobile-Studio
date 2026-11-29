import Foundation

enum PreviewStatus: String {
    case connecting = "Connecting"
    case buffering = "Buffering"
    case live = "Live"
    case reconnecting = "Reconnecting"
    case unavailable = "Stream unavailable"
}

extension CameraURLs {
    func previewURL(for role: CameraRole, mode: OperatingMode) -> URL? {
        if mode == .demo {
            return URL(string: "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4")
        }
        guard let control = self[role], let host = control.host else { return nil }
        var url = URLComponents()
        url.scheme = "rtsp"
        url.host = host
        url.port = 8554
        url.path = "/preview"
        return url.url
    }
}

struct PreviewSample {
    let displayedFrames: Int
    let buffering: Bool
    let failed: Bool
    var bytes = 0
    var decoded = 0
    var state = "opening"

    var diagnostic: String {
        let stage: String
        if displayedFrames > 0 { stage = "Video output" }
        else if decoded > 0 { stage = "Decoded video, waiting for display" }
        else if bytes > 0 { stage = "Receiving media, waiting for decode" }
        else { stage = "No media observed. Check RTSP negotiation and camera startup." }
        return "\(stage) · \(state) · \(bytes) B · \(decoded) decoded · \(displayedFrames) displayed"
    }
}

struct PreviewGeometry {
    static func fitted(video: CGSize, rotation: Int, inside panel: CGSize) -> CGSize {
        let turned = rotation % 180 != 0
        let width = turned ? video.height : video.width
        let height = turned ? video.width : video.height
        guard width > 0, height > 0, panel.width > 0, panel.height > 0 else { return .zero }
        let scale = min(panel.width / width, panel.height / height)
        return CGSize(width: width * scale, height: height * scale)
    }
}

@MainActor
protocol PreviewPlayback: AnyObject {
    func start()
    func sample() -> PreviewSample
    func stop()
}

@MainActor
final class PreviewConnection {
    private var playback: (any PreviewPlayback)?
    private var task: Task<Void, Never>?

    @discardableResult
    func connect(make: @escaping @MainActor (Bool) -> any PreviewPlayback,
                 report: @escaping @MainActor (PreviewStatus, String) -> Void,
                 wait: @escaping (Duration) async throws -> Void = { try await Task.sleep(for: $0) }) -> Task<Void, Never> {
        stop()
        let connection = Task {
            var softwareDecoder = false
            for attempt in 1...3 {
                guard !Task.isCancelled else { return }
                report(.connecting, "Opening stream (attempt \(attempt)/3)")
                let usingSoftware = softwareDecoder
                let session = make(usingSoftware)
                playback = session
                session.start()
                var lastFrames = 0
                var quietTicks = 0
                var reason = "Waiting for camera startup"
                // Cold on-demand startup and a stalled previously-live stream have separate deadlines.
                while quietTicks < (lastFrames == 0 ? 50 : 12) {
                    do { try await wait(.milliseconds(500)) } catch { return }
                    guard !Task.isCancelled else { return }
                    let sample = session.sample()
                    reason = (usingSoftware ? "Software decoder requested · " : "") + sample.diagnostic
                    softwareDecoder = usingSoftware || (sample.displayedFrames == 0 && (sample.bytes > 0 || sample.decoded > 0))
                    if sample.failed { break }
                    if sample.displayedFrames > lastFrames {
                        lastFrames = sample.displayedFrames
                        quietTicks = 0
                        report(.live, reason)
                    } else {
                        quietTicks += 1
                        if lastFrames > 0 && quietTicks >= 4 {
                            reason = "Display stalled · " + reason
                            report(.buffering, reason)
                        } else if lastFrames == 0 {
                            report(sample.buffering ? .buffering : .connecting, reason)
                        }
                    }
                }
                session.stop()
                playback = nil
                if attempt == 3 { report(.unavailable, reason); return }
                report(.reconnecting, reason)
                do { try await wait(.seconds(attempt)) } catch { return }
            }
        }
        task = connection
        return connection
    }

    func stop() {
        task?.cancel()
        task = nil
        playback?.stop()
        playback = nil
    }
}
