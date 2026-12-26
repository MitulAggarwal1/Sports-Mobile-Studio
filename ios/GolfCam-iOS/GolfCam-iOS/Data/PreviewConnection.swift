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
    @discardableResult func stop() -> Task<Void, Never>?
}

enum PreviewEngine {
    case native, vlc, software
}

@MainActor
final class AlignmentSessions {
    let face = PreviewConnection()
    let dtl = PreviewConnection()

    func release() async {
        // Stop both producers before waiting for either socket to close.
        let first = face.finish()
        let second = dtl.finish()
        await first?.value
        await second?.value
    }
}

@MainActor
final class PreviewConnection {
    private var playback: (any PreviewPlayback)?
    private var task: Task<Void, Never>?

    private var owner: UUID?
    private var closing: Task<Void, Never>?
    private var finished = false

    @discardableResult
    func connect(owner: UUID = UUID(), rtsp: Bool = true, make: @escaping @MainActor (PreviewEngine) -> any PreviewPlayback,
                 report: @escaping @MainActor (PreviewStatus, String) -> Void,
                 wait: @escaping (Duration) async throws -> Void = { try await Task.sleep(for: $0) }) -> Task<Void, Never> {
        guard !finished else { return Task {} }
        stop()
        self.owner = owner
        let connection = Task {
            await closing?.value
            var engine: PreviewEngine = rtsp ? .native : .vlc
            var previous = ""
            for attempt in 1...3 {
                guard !Task.isCancelled else { return }
                report(.connecting, "Opening stream (attempt \(attempt)/3)" + previous)
                let session = make(engine)
                playback = session
                session.start()
                var lastFrames = 0
                var quietTicks = 0
                var reason = "Waiting for camera startup"
                var mediaTicks = 0
                // Allow cold on-demand startup. Once RTP arrives, several missed
                // one-second GOPs warrant recovery sooner than a cold start.
                while quietTicks < (lastFrames == 0 ? 30 : 10) && mediaTicks < 12 {
                    do { try await wait(.milliseconds(500)) } catch { return }
                    guard !Task.isCancelled else { return }
                    let sample = session.sample()
                    let prefix = engine == .software ? "VLC software requested" : engine == .vlc ? "VLC" : "Native RTSP"
                    reason = "\(prefix) · attempt \(attempt)/3 · " + sample.diagnostic
                    if sample.bytes > 0 && sample.displayedFrames == 0 { mediaTicks += 1 }
                    if sample.failed { break }
                    if sample.displayedFrames > lastFrames {
                        lastFrames = sample.displayedFrames
                        quietTicks = 0
                        report(.live, reason + previous)
                    } else {
                        quietTicks += 1
                        if lastFrames > 0 && quietTicks >= 4 {
                            reason = "Display stalled · " + reason
                            report(.buffering, reason)
                        } else if lastFrames == 0 {
                            report(sample.buffering ? .buffering : .connecting, reason + previous)
                        }
                    }
                }
                closing = session.stop()
                playback = nil
                await closing?.value
                guard !Task.isCancelled else { return }
                if attempt == 3 { report(.unavailable, reason + previous); return }
                if engine == .native { previous = "\nPrevious attempt · " + reason }
                if engine != .native || lastFrames == 0 {
                    engine = attempt == 1 ? .vlc : .software
                }
                report(.reconnecting, reason)
                do { try await wait(.seconds(attempt)) } catch { return }
            }
        }
        task = connection
        return connection
    }

    func stop(owner: UUID? = nil) {
        // A delayed dismantle of an old SwiftUI surface must not kill its replacement.
        guard owner == nil || owner == self.owner else { return }
        self.owner = nil
        task?.cancel()
        task = nil
        if let playback { closing = playback.stop() }
        playback = nil
    }

    func finish() -> Task<Void, Never>? {
        finished = true
        stop()
        return closing
    }
}
