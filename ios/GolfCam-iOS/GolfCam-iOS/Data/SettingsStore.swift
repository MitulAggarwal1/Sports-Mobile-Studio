import Foundation

@MainActor
final class SettingsStore: ObservableObject {
    @Published private(set) var settings: GolfCamSettings
    private let defaults: UserDefaults
    private let encoder = JSONEncoder()

    private enum Key {
        static let settings = "golfcam.settings.v1"
        static let cachedURLs = "golfcam.cached-camera-urls.v1"
    }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        let decoder = JSONDecoder()
        settings = defaults.data(forKey: Key.settings)
            .flatMap { try? decoder.decode(GolfCamSettings.self, from: $0) } ?? GolfCamSettings()
    }

    func save(_ value: GolfCamSettings) throws {
        guard value.url(for: .face) != nil else { throw GolfCamError.invalidURL(value.faceURL) }
        guard value.url(for: .dtl) != nil else { throw GolfCamError.invalidURL(value.dtlURL) }
        var normalized = value
        normalized.faceURL = value.faceURL.normalizedCameraURL
        normalized.dtlURL = value.dtlURL.normalizedCameraURL
        normalized.recordingDurationSeconds = min(30, max(3, value.recordingDurationSeconds))
        let rotations = [0, 90, 180, 270]
        normalized.facePreviewRotation = rotations.contains(value.facePreviewRotation) ? value.facePreviewRotation : 90
        normalized.dtlPreviewRotation = rotations.contains(value.dtlPreviewRotation) ? value.dtlPreviewRotation : 90
        defaults.set(try encoder.encode(normalized), forKey: Key.settings)
        settings = normalized
    }

    func restoreDefaults() {
        defaults.removeObject(forKey: Key.settings)
        settings = GolfCamSettings()
    }

    func cachedURLs() -> CameraURLs {
        let decoder = JSONDecoder()
        return defaults.data(forKey: Key.cachedURLs)
            .flatMap { try? decoder.decode(CameraURLs.self, from: $0) } ?? CameraURLs()
    }

    func cache(_ urls: CameraURLs) {
        defaults.set(try? encoder.encode(urls), forKey: Key.cachedURLs)
    }
}
