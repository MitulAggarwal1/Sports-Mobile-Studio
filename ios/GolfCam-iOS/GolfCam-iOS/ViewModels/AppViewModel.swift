import Combine
import Foundation

enum AppState: Equatable {
    case discovering(String)
    case ready(cameras: [CameraUnit], summary: String)
    case recording(cameras: [CameraUnit], elapsedSeconds: Int)
    case working(cameras: [CameraUnit], stage: CaptureStage, detail: String)
    case swingSelection(cameras: [CameraUnit], raw: GolfSession, detection: SwingDetectionResult?, review: PostStopCandidateReview?, error: String?)
    case review(GolfSession)
    case error(String)
}

@MainActor
final class AppViewModel: ObservableObject {
    @Published private(set) var state: AppState = .discovering("Starting camera check")
    @Published var showSettings = false
    @Published var showVideoBank = false
    @Published var showAlignment = false
    @Published var showAddGolfCam = false
    @Published private(set) var captures: [LocalCapture] = []
    @Published private(set) var testResults: [CameraRole: String] = [:]
    @Published private(set) var settings: GolfCamSettings
    @Published private(set) var systemMembership: GolfCamSystemMembership
    let swingLab: SwingDetectionLabController

    private let settingsStore: SettingsStore
    private let client: CameraHTTPClient
    private let discovery: CameraDiscovery
    private let captureBank: CaptureBank
    private var activeURLs = CameraURLs()
    private var discoveryTask: Task<Void, Never>?
    private var captureTask: Task<Void, Never>?
    private var countdownTask: Task<Void, Never>?
    private var activeRepository: (any CameraRepository)?
    private let swingWorkflow = PostStopSwingWorkflow()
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
        self.systemMembership = store.systemMembership()
        self.client = client
        self.captureBank = captureBank
        self.swingLab = SwingDetectionLabController(bank: captureBank)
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
            systemMembership = settingsStore.systemMembership()
            let configured = systemMembership.hasValidRoles ? systemMembership.roleURLs : CameraURLs(face: settings.url(for: .face), dtl: settings.url(for: .dtl))
            var cached = settingsStore.cachedURLs()
            if cached.face == nil { cached.face = configured.face }
            if cached.dtl == nil { cached.dtl = configured.dtl }
            let result = await discovery.discover(cached: cached, configured: configured) { phase in
                await MainActor.run { self.state = .discovering(phase.message) }
            }
            guard !Task.isCancelled else { return }
            activeURLs = result.urls
            settingsStore.cache(result.urls)
            var refreshedMembership = systemMembership
            for camera in result.cameras.values {
                guard let identity = try? await client.device(at: camera.baseURL).value else { continue }
                if refreshedMembership.camera1?.deviceId == identity.deviceId { refreshedMembership.camera1?.baseURL = camera.baseURL }
                if refreshedMembership.camera2?.deviceId == identity.deviceId { refreshedMembership.camera2?.baseURL = camera.baseURL }
            }
            if refreshedMembership != systemMembership {
                systemMembership = refreshedMembership
                try? settingsStore.saveSystemMembership(refreshedMembership)
            }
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
                captureTask = nil
            }
            do {
                let repository: any CameraRepository
                if currentSettings.operatingMode == .demo {
                    repository = DemoCameraRepository()
                } else {
                    repository = RestCameraRepository(urls: urls, client: client, captureBank: captureBank)
                }
                activeRepository = repository
                try await repository.startRecording { stage in
                    await MainActor.run { self.apply(stage: stage, cameras: cameras) }
                }
                guard !Task.isCancelled else { return }
                state = .recording(cameras: cameras, elapsedSeconds: 0)
                startElapsedTimer(cameras: cameras)
            } catch is CancellationError {
                activeRepository = nil
                return
            } catch {
                activeRepository = nil
                state = .error(error.localizedDescription)
            }
        }
    }

    func stopRecording() {
        guard captureTask == nil, let repository = activeRepository, case .recording(let cameras, _) = state else { return }
        captureTask = Task { [weak self] in
            guard let self else { return }
            defer { captureTask = nil; activeRepository = nil; countdownTask?.cancel(); countdownTask = nil }
            do {
                let session = try await repository.stopRecording { stage in
                    await MainActor.run { self.apply(stage: stage, cameras: cameras) }
                }
                await detectSwing(session: session, cameras: cameras)
            } catch is CancellationError { return }
            catch { state = .error(error.localizedDescription) }
        }
    }

    private func apply(stage: CaptureStage, cameras: [CameraUnit]) {
        switch stage {
        case .preparing:
            state = .working(cameras: cameras, stage: stage, detail: "Starting both cameras…")
        case .recording:
            state = .recording(cameras: cameras, elapsedSeconds: 0)
        case .finalizing:
            state = .working(cameras: cameras, stage: stage, detail: "Stopping both cameras and finalizing video…")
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

    private func startElapsedTimer(cameras: [CameraUnit]) {
        countdownTask?.cancel()
        countdownTask = Task { [weak self] in
            var elapsed = 0
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1)); elapsed += 1
                guard let self, !Task.isCancelled else { return }
                if case .recording = state { state = .recording(cameras: cameras, elapsedSeconds: elapsed) }
            }
        }
    }

    private func detectSwing(session: GolfSession, cameras: [CameraUnit]) async {
        state = .working(cameras: cameras, stage: .processing, detail: "Analyzing Face-On video for swings…")
        do {
            let detection = try await swingWorkflow.detectFaceOn(session: session)
            let review = try await swingWorkflow.prepareCandidateReview(session: session, detection: detection)
            state = .swingSelection(cameras: cameras, raw: session, detection: detection, review: review, error: nil)
        } catch {
            state = .swingSelection(cameras: cameras, raw: session, detection: nil, review: nil, error: error.localizedDescription)
        }
    }

    func retryPostStopDetection() {
        guard case .swingSelection(let cameras, let raw, _, _, _) = state else { return }
        Task { await detectSwing(session: raw, cameras: cameras) }
    }

    func previousCandidate() {
        guard case .swingSelection(let cameras, let raw, let detection, var review?, let error) = state else { return }
        review.currentIndex = max(0, review.currentIndex - 1)
        state = .swingSelection(cameras: cameras, raw: raw, detection: detection, review: review, error: error)
    }

    func nextCandidate() {
        guard case .swingSelection(let cameras, let raw, let detection, var review?, let error) = state else { return }
        review.currentIndex = min(review.items.count - 1, review.currentIndex + 1)
        state = .swingSelection(cameras: cameras, raw: raw, detection: detection, review: review, error: error)
    }

    func useCandidate(_ index: Int) {
        guard case .swingSelection(let cameras, let raw, _, let review?, _) = state,
              let preview = review.items.first(where: { $0.candidateIndex == index }) else { return }
        state = .working(cameras: cameras, stage: .processing, detail: "Creating frame-accurate synchronized clips…")
        Task {
            do {
                let result = try await swingWorkflow.trimCandidate(session: raw, preview: preview)
                state = .review(await swingWorkflow.trimmedSession(from: result))
            } catch { state = .swingSelection(cameras: cameras, raw: raw, detection: nil, review: review, error: error.localizedDescription) }
        }
    }

    func reviewRawCapture() {
        guard case .swingSelection(_, let raw, _, _, _) = state else { return }
        state = .review(raw)
    }

    func makeAddGolfCamViewModel() -> AddGolfCamViewModel { AddGolfCamViewModel(store: settingsStore, cameraClient: client) }

    func openSystemManagement() {
        showSettings = false
        Task { @MainActor in
            await Task.yield()
            showAddGolfCam = true
        }
    }

    func finishAddGolfCam() {
        settings = settingsStore.settings
        systemMembership = settingsStore.systemMembership()
        scan()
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
