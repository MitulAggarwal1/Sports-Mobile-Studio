import Foundation

protocol CameraRepository: Sendable {
    func discover() async -> [CameraUnit]
    func startRecording(progress: @escaping @Sendable (CaptureStage) async -> Void) async throws
    func stopRecording(progress: @escaping @Sendable (CaptureStage) async -> Void) async throws -> GolfSession
}

actor DemoCameraRepository: CameraRepository {
    private var recording = false

    func discover() async -> [CameraUnit] {
        try? await Task.sleep(for: .milliseconds(350))
        return [
            CameraUnit(role: .face, baseURL: URL(string: "https://demo.invalid")!, hostname: "Demo Face", healthy: true, ready: true, state: "ready", error: nil),
            CameraUnit(role: .dtl, baseURL: URL(string: "https://demo.invalid")!, hostname: "Demo DTL", healthy: true, ready: true, state: "ready", error: nil)
        ]
    }

    func startRecording(progress: @escaping @Sendable (CaptureStage) async -> Void) async throws {
        guard !recording else { throw GolfCamError.captureInProgress }
        await progress(.preparing)
        try await Task.sleep(for: .milliseconds(300))
        await progress(.recording)
        recording = true
    }

    func stopRecording(progress: @escaping @Sendable (CaptureStage) async -> Void) async throws -> GolfSession {
        guard recording else { throw GolfCamError.noActiveCapture }
        recording = false
        await progress(.finalizing)
        try await Task.sleep(for: .milliseconds(300))
        let sample = URL(string: "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4")!
        return GolfSession(id: "demo-session", faceVideoURL: sample, dtlVideoURL: sample, fps: 30,
                           faceRecordingStartedAtSeconds: 0, dtlRecordingStartedAtSeconds: 0)
    }
}
