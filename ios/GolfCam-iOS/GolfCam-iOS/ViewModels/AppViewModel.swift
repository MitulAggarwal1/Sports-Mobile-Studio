import Foundation

enum AppState: Equatable {
    case discovering(String)
    case ready(cameras: [CameraUnit], summary: String)
    case recording(cameras: [CameraUnit], secondsRemaining: Int)
    case working(cameras: [CameraUnit], stage: CaptureStage, detail: String)
    case review(GolfSession)
    case error(String)
}

@MainActor
final class AppViewModel: ObservableObject {
    @Published private(set) var state: AppState = .discovering("Starting camera check")
    @Published var showSettings = false
    @Published var showVideoBank = false
    @Published var showAlignment = false
    @Published private(set) var captures: [LocalCapture] = []
    @Published private(set) var testResults: [CameraRole: String] = [:]
    @Published private(set) var settings: GolfCamSettings

    private let settingsStore: SettingsStore
    private let client: CameraHTTPClient
    private let discovery: CameraDiscovery
    private let captureBank: CaptureBank
    private var activeURLs = CameraURLs()
    private var discoveryTask: Task<Void, Never>?
    private var captureTask: Task<Void, Never>?
    private var countdownTask: Task<Void, Never>?
    private var reviewReturnsToBank = false

    init(
        settingsStore: SettingsStore? = nil,
        client: CameraHTTPClient = URLSessionCameraClient.shared,
        captureBank: CaptureBank = CaptureBank(),
        discovery: CameraDiscovery? = nil
    ) {
        let store = settingsStore ?? SettingsStore()
        self.settingsStore = store
        self.settings = store.settings
        self.client = client
        self.captureBank = captureBank
        self.discovery = discovery ?? CameraDiscovery(client: client)
    }

    deinit {
        discoveryTask?.cancel()
        captureTask?.cancel()
        countdownTask?.cancel()
    }

    func start() { if discoveryTask == nil { scan() } }

    func scan() {
        guard discoveryTask == nil else { return }
        discoveryTask = Task { [weak self] in
            guard let self else { return }
            defer { discoveryTask = nil }
            if settings.operatingMode == .demo {
                state = .discovering("Starting Demo cameras")
                let cameras = await DemoCameraRepository().discover()
                state = .ready(cameras: cameras, summary: "Demo cameras ready")
                return
            }
            state = .discovering("Checking cached cameras")
            let configured = CameraURLs(face: settings.url(for: .face), dtl: settings.url(for: .dtl))
            let result = await discovery.discover(cached: settingsStore.cachedURLs(), configured: configured) { phase in
                await MainActor.run { self.state = .discovering(phase.message) }
            }
            guard !Task.isCancelled else { return }
            activeURLs = result.urls
            settingsStore.cache(result.urls)
            let cameras = CameraRole.allCases.map { role in
                result.cameras[role] ?? CameraUnit(
                    role: role,
                    baseURL: configured[role] ?? URL(string: "http://0.0.0.0")!,
                    hostname: "Not found",
                    healthy: false,
                    ready: false,
                    state: "offline",
                    error: "Not found"
                )
            }
            for camera in cameras { testResults[camera.role] = camera.ready ? "Healthy • Ready" : camera.error ?? "Camera offline" }
            let found = cameras.filter(\.healthy).map { "\($0.role.title) found" }
            let summary = (found + result.diagnostics.suffix(1)).joined(separator: " • ")
            state = .ready(cameras: cameras, summary: summary.isEmpty ? "No cameras found" : summary)
        }
    }

    func record() {
        guard captureTask == nil, case .ready(let cameras, _) = state, cameras.count == 2, cameras.allSatisfy(\.ready) else { return }
        reviewReturnsToBank = false
        let currentSettings = settings
        let urls = activeURLs
        captureTask = Task { [weak self] in
            guard let self else { return }
            defer {
                countdownTask?.cancel()
                countdownTask = nil
                captureTask = nil
            }
            do {
                let repository: any CameraRepository
                if currentSettings.operatingMode == .demo {
                    repository = DemoCameraRepository()
                } else {
                    repository = RestCameraRepository(urls: urls, client: client, captureBank: captureBank)
                }
                let duration = currentSettings.operatingMode == .rest ? 10 : currentSettings.recordingDurationSeconds
                let session = try await repository.startRecording(durationSeconds: duration) { stage in
                    await MainActor.run { self.apply(stage: stage, cameras: cameras, duration: duration) }
                }
                guard !Task.isCancelled else { return }
                state = .review(session)
            } catch is CancellationError {
                return
            } catch {
                state = .error(error.localizedDescription)
            }
        }
    }

    private func apply(stage: CaptureStage, cameras: [CameraUnit], duration: Int) {
        switch stage {
        case .preparing:
            state = .working(cameras: cameras, stage: stage, detail: "Starting both cameras…")
        case .recording:
            if countdownTask == nil {
                state = .recording(cameras: cameras, secondsRemaining: duration)
                countdownTask = Task { [weak self] in
                    for remaining in stride(from: duration - 1, through: 0, by: -1) {
                        try? await Task.sleep(for: .seconds(1))
                        guard let self, !Task.isCancelled else { return }
                        if case .recording = self.state { self.state = .recording(cameras: cameras, secondsRemaining: remaining) }
                    }
                }
            }
        case .processing:
            countdownTask?.cancel()
            countdownTask = nil
            state = .working(cameras: cameras, stage: stage, detail: "Cameras are preparing the videos…")
        case .downloading:
            countdownTask?.cancel()
            countdownTask = nil
            state = .working(cameras: cameras, stage: stage, detail: "Downloading both videos…")
        case .ready: break
        }
    }

    func testCamera(_ role: CameraRole) {
        testResults[role] = "Checking…"
        Task {
            guard let url = settings.url(for: role) else { testResults[role] = "Invalid URL"; return }
            do {
                let health = try await client.health(at: url)
                let status = try await client.status(at: url).value
                testResults[role] = health.ok && health.role == role && status.isReadyForCapture ? "Healthy • Ready" : "Connected but not ready"
            } catch { testResults[role] = error.localizedDescription }
        }
    }

    func saveSettings(_ value: GolfCamSettings) {
        do { try settingsStore.save(value); settings = settingsStore.settings }
        catch { state = .error(error.localizedDescription) }
    }

    func restoreDefaults() { settingsStore.restoreDefaults(); settings = settingsStore.settings }

    func closeSettings() { showSettings = false; scan() }

    func openBank() { showVideoBank = true; refreshBank() }

    func openAlignment() { showAlignment = true }

    func refreshBank() {
        Task { captures = await captureBank.captures() }
    }

    func open(_ capture: LocalCapture) {
        reviewReturnsToBank = true
        showVideoBank = false
        state = .review(capture.session)
    }

    func leaveReview() {
        if reviewReturnsToBank {
            reviewReturnsToBank = false
            openBank()
        } else { scan() }
    }
}
