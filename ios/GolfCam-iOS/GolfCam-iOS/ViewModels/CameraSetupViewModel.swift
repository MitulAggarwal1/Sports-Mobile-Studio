import Combine
import Foundation

enum ExposureMode: String, CaseIterable, Identifiable {
    case auto = "Auto"
    case manual = "Manual"
    var id: Self { self }
}

struct CameraConfigDraft: Equatable {
    var template: CameraConfig
    var bitrateMbps: String
    var exposureMode: ExposureMode
    var manualShutterUs: String

    init(config: CameraConfig) {
        template = config
        bitrateMbps = Self.formatMbps(config.recording.bitrate)
        exposureMode = config.recording.shutterUs == nil ? .auto : .manual
        manualShutterUs = config.recording.shutterUs.map(String.init) ?? ""
    }

    func config() throws -> CameraConfig {
        guard let mbps = Decimal(string: bitrateMbps.trimmingCharacters(in: .whitespaces)), mbps > 0 else {
            throw DraftError("Bitrate must be a positive number in Mbps.")
        }
        let bitsDecimal = mbps * 1_000_000
        let bitsNumber = NSDecimalNumber(decimal: bitsDecimal)
        guard bitsNumber != .notANumber,
              bitsNumber.decimalValue == Decimal(bitsNumber.int64Value) else {
            throw DraftError("Bitrate must resolve to a whole number of bits per second.")
        }
        var output = template
        output.recording.bitrate = bitsNumber.int64Value
        if exposureMode == .auto {
            output.recording.shutterUs = nil
        } else {
            guard let shutter = Int64(manualShutterUs.trimmingCharacters(in: .whitespaces)), shutter > 0 else {
                throw DraftError("Manual shutter must be a positive whole number of microseconds.")
            }
            output.recording.shutterUs = shutter
        }
        return output
    }

    mutating func restoreRecommended() {
        template.recording.width = 1280
        template.recording.height = 720
        template.recording.fps = 30
        template.recording.bitrate = 12_000_000
        template.recording.sensorMode = "2304:1296:10"
        template.recording.shutterUs = nil
        template.recording.autofocusMode = "auto"
        bitrateMbps = "12"
        exposureMode = .auto
    }

    private static func formatMbps(_ bitrate: Int64) -> String {
        let value = Decimal(bitrate) / 1_000_000
        return NSDecimalNumber(decimal: value).stringValue
    }
}

struct DraftError: LocalizedError {
    let text: String
    init(_ text: String) { self.text = text }
    var errorDescription: String? { text }
}

@MainActor
final class CameraSetupViewModel: ObservableObject {
    struct CardState {
        var loading = false
        var saving = false
        var busy = false
        var saved: CameraConfig?
        var draft: CameraConfigDraft?
        var forceDirty = false
        var error: String?
        var confirmation: String?

        var dirty: Bool {
            guard let draft, let saved else { return forceDirty }
            return forceDirty || (try? draft.config()) != saved
        }
        var canSave: Bool { dirty && !loading && !saving && !busy && draft != nil }
    }

    @Published private(set) var cards: [CameraRole: CardState] = Dictionary(
        uniqueKeysWithValues: CameraRole.allCases.map { ($0, CardState()) }
    )

    let settings: GolfCamSettings
    private let client: CameraHTTPClient
    private var tasks: [CameraRole: Task<Void, Never>] = [:]

    init(settings: GolfCamSettings, client: CameraHTTPClient = URLSessionCameraClient.shared) {
        self.settings = settings
        self.client = client
    }

    var hasUnsavedChanges: Bool { cards.values.contains(where: \.dirty) }
    func card(_ role: CameraRole) -> CardState { cards[role] ?? CardState() }

    func loadAll() { CameraRole.allCases.forEach(refresh) }

    func refresh(_ role: CameraRole) {
        guard !card(role).saving else { return }
        tasks[role]?.cancel()
        update(role) { $0.loading = true; $0.error = nil; $0.confirmation = nil }
        tasks[role] = Task { [weak self] in
            guard let self, let url = settings.url(for: role) else { return }
            do {
                let status = try? await client.status(at: url).value
                let config = try await client.config(at: url).value
                guard !Task.isCancelled else { return }
                update(role) {
                    $0.loading = false
                    $0.busy = status?.busy == true || ["recording", "processing"].contains(status?.state?.lowercased() ?? "")
                    $0.saved = config
                    $0.draft = CameraConfigDraft(config: config)
                    $0.forceDirty = false
                }
            } catch is CancellationError {
                return
            } catch {
                update(role) { $0.loading = false; $0.error = self.setupMessage(error) }
            }
        }
    }

    func edit(_ role: CameraRole, _ change: (inout CameraConfigDraft) -> Void) {
        update(role) {
            guard var draft = $0.draft else { return }
            change(&draft)
            $0.draft = draft
            $0.forceDirty = false
            $0.error = nil
            $0.confirmation = nil
        }
    }

    func restoreRecommended(_ role: CameraRole) {
        update(role) {
            guard var draft = $0.draft else { return }
            draft.restoreRecommended()
            $0.draft = draft
            $0.forceDirty = true
            $0.error = nil
            $0.confirmation = nil
        }
    }

    func save(_ role: CameraRole) {
        guard card(role).canSave, let url = settings.url(for: role), let draft = card(role).draft else { return }
        let requested: CameraConfig
        do { requested = try draft.config() }
        catch { update(role) { $0.error = error.localizedDescription }; return }
        update(role) { $0.saving = true; $0.error = nil; $0.confirmation = nil }
        Task { [weak self] in
            guard let self else { return }
            do {
                let response = try await client.updateConfig(at: url, config: requested).value
                guard response.updated else { throw DraftError("Camera did not confirm the settings update.") }
                update(role) {
                    $0.saving = false; $0.busy = false; $0.saved = response.config
                    $0.draft = CameraConfigDraft(config: response.config); $0.forceDirty = false
                    $0.confirmation = "Settings saved"
                }
            } catch {
                update(role) { $0.saving = false; $0.error = self.setupMessage(error) }
            }
        }
    }

    private func update(_ role: CameraRole, _ body: (inout CardState) -> Void) {
        var value = card(role); body(&value); cards[role] = value
    }

    private func setupMessage(_ error: Error) -> String {
        if case GolfCamError.http(_, _, let code, _) = error {
            if code == 409 { return "Camera settings cannot be changed while recording or processing." }
            if code == 400 { return "The camera rejected these settings." }
        }
        return error.localizedDescription
    }
}

func formattedSensorMode(_ value: String) -> String {
    let values = value.split(separator: ":")
    return values.count == 3 ? "\(values[0]) × \(values[1]) — \(values[2])-bit" : value
}

func formattedShutter(_ microseconds: Int64) -> String {
    guard microseconds > 0 else { return "\(microseconds) µs" }
    let denominator = 1_000_000 / microseconds
    return denominator > 0 && 1_000_000 % microseconds == 0 ? "\(microseconds) µs = 1/\(denominator) s" : "\(microseconds) µs"
}
