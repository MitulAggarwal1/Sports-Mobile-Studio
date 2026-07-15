import Foundation

protocol CameraRepository: Sendable {
    func discover() async -> [CameraUnit]
    func startRecording(
        durationSeconds: Int,
        progress: @escaping @Sendable (CaptureStage) async -> Void
    ) async throws -> GolfSession
}

struct DemoCameraRepository: CameraRepository {
    func discover() async -> [CameraUnit] {
        try? await Task.sleep(for: .milliseconds(350))
        return [
            CameraUnit(role: .face, baseURL: URL(string: "https://demo.invalid")!, hostname: "Demo Face", healthy: true, ready: true, state: "ready", error: nil),
            CameraUnit(role: .dtl, baseURL: URL(string: "https://demo.invalid")!, hostname: "Demo DTL", healthy: true, ready: true, state: "ready", error: nil)
        ]
    }

    func startRecording(
        durationSeconds: Int,
        progress: @escaping @Sendable (CaptureStage) async -> Void
    ) async throws -> GolfSession {
        await progress(.preparing)
        try await Task.sleep(for: .milliseconds(300))
        await progress(.recording)
        try await Task.sleep(for: .seconds(durationSeconds))
        await progress(.processing)
        try await Task.sleep(for: .milliseconds(300))
        let sample = URL(string: "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4")!
        return GolfSession(id: "demo-session", faceVideoURL: sample, dtlVideoURL: sample, fps: 30)
    }
}
