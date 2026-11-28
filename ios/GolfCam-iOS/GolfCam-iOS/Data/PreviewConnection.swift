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
    func connect(make: @escaping @MainActor () -> any PreviewPlayback,
                 report: @escaping @MainActor (PreviewStatus, String) -> Void,
                 wait: @escaping (Duration) async throws -> Void = { try await Task.sleep(for: $0) }) -> Task<Void, Never> {
        stop()
        let connection = Task {
            for attempt in 1...3 {
                guard !Task.isCancelled else { return }
                report(.connecting, "Opening stream (attempt \(attempt)/3)")
                let session = make()
                playback = session
                session.start()
                var lastFrames = 0
                var quietTicks = 0
                var reason = "No video frames received"
                // Allow 15 seconds for the Pi to start its on-demand encoder.
                while quietTicks < (lastFrames == 0 ? 30 : 12) {
                    do { try await wait(.milliseconds(500)) } catch { return }
                    guard !Task.isCancelled else { return }
                    let sample = session.sample()
                    if sample.failed { reason = "Stream ended or RTSP connection failed"; break }
                    if sample.displayedFrames > lastFrames {
                        lastFrames = sample.displayedFrames
                        quietTicks = 0
                        report(.live, "")
                    } else {
                        quietTicks += 1
                        if lastFrames > 0 && quietTicks >= 4 {
                            reason = "Video frames stopped arriving"
                            report(.buffering, reason)
                        } else if lastFrames == 0 && sample.buffering {
                            report(.buffering, "Waiting for the first frame")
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
