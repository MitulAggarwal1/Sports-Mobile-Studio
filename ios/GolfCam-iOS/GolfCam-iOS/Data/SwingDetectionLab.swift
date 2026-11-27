import AVFoundation
import CryptoKit
import Combine
import Foundation

enum SwingLabDeveloperLabel: String, Codable, CaseIterable, Sendable {
    case realSwing = "REAL_SWING"
    case practiceSwing = "PRACTICE_SWING"
    case partialSwing = "PARTIAL_SWING"
    case notASwing = "NOT_A_SWING"
    case badDetection = "BAD_DETECTION"
    var title: String {
        switch self {
        case .realSwing: "Real swing"
        case .practiceSwing: "Practice swing"
        case .partialSwing: "Partial / half swing"
        case .notASwing: "Not a swing"
        case .badDetection: "Bad detection"
        }
    }
}

enum SwingLabNotSwingSubtype: String, Codable, CaseIterable, Sendable {
    case setup, waggle, walking, addressMovement, other
    var title: String { rawValue.replacingOccurrences(of: "Movement", with: " movement").capitalized }
}

struct SwingLabSource: Codable, Equatable, Sendable, Identifiable {
    let id: String
    let captureID: String
    let facePath: String
    let dtlPath: String?
    let faceRecordingStartedAtSeconds: Double?
    let dtlRecordingStartedAtSeconds: Double?
    let identity: String
}

struct SwingLabAnalysis: Codable, Equatable, Sendable, Identifiable {
    let source: SwingLabSource
    let result: SwingDetectionResult
    var labels: [String: SwingLabDeveloperLabel]
    var notSwingSubtypes: [String: SwingLabNotSwingSubtype]
    var containsUndetectedSwing: Bool
    var id: String { source.id }

    func candidateKey(_ index: Int) -> String { "\(source.identity)|\(index)|\(result.candidates[index].id)" }
}

struct SwingVerifierSample: Codable, Sendable {
    let candidateID: String
    let captureGroupID: String
    let captureID: String
    let candidateIndex: Int
    let humanLabel: String
    let binaryTarget: String?
    let includedInBinaryV1: Bool
    let exclusionReason: String?
    let notSwingSubtype: String?
    let candidateStartSeconds: Double
    let candidateEndSeconds: Double
    let paddedStartSeconds: Double
    let paddedEndSeconds: Double
    let faceOnPath: String
    let dtlPath: String?
    let faceRecordingStartedAtSeconds: Double?
    let dtlRecordingStartedAtSeconds: Double?
    let motionScore: Double
    let detectorVersion: String
    let sourceIdentity: String
}

struct SwingVerifierManifest: Codable, Sendable {
    let schemaVersion: Int
    let createdAt: String
    let frameCountPerIncludedSample: Int
    let splitUnit: String
    let samples: [SwingVerifierSample]
}

@MainActor
final class SwingDetectionLabController: ObservableObject {
    @Published private(set) var captures: [LocalCapture] = []
    @Published private(set) var analyses: [SwingLabAnalysis] = []
    @Published private(set) var busy = false
    @Published private(set) var progress = ""
    @Published private(set) var error: String?
    @Published var selectedAnalysis = 0
    @Published var selectedCandidate = 0
    @Published private(set) var ballResults: [String: CombinedBallStateValidationResult] = [:]

    private let bank: CaptureBank
    private let engine: any SwingDetectionEngine
    private let root: URL
    private var task: Task<Void, Never>?
    private let ballValidator = AVFoundationBallStateValidator()

    init(bank: CaptureBank, engine: any SwingDetectionEngine = AVFoundationSwingDetectionEngine()) {
        self.bank = bank
        self.engine = engine
        let base = (try? FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)) ?? FileManager.default.temporaryDirectory
        root = base.appending(path: "debug", directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        if let data = try? Data(contentsOf: root.appending(path: "swing-detection-dataset.json")),
           let saved = try? JSONDecoder().decode([SwingLabAnalysis].self, from: data) { analyses = saved }
    }

    deinit { task?.cancel() }

    func refresh() { Task { captures = await bank.captures() } }

    func analyze(_ capture: LocalCapture) {
        let source = SwingLabSource(id: capture.id, captureID: capture.id, facePath: capture.session.faceVideoURL.path,
                                    dtlPath: capture.session.dtlVideoURL.path,
                                    faceRecordingStartedAtSeconds: capture.session.faceRecordingStartedAtSeconds,
                                    dtlRecordingStartedAtSeconds: capture.session.dtlRecordingStartedAtSeconds,
                                    identity: Self.identity(for: capture.session.faceVideoURL))
        analyze(sources: [source])
    }

    func analyzeAll() {
        let sources = captures.map {
            SwingLabSource(id: $0.id, captureID: $0.id, facePath: $0.session.faceVideoURL.path, dtlPath: $0.session.dtlVideoURL.path,
                           faceRecordingStartedAtSeconds: $0.session.faceRecordingStartedAtSeconds,
                           dtlRecordingStartedAtSeconds: $0.session.dtlRecordingStartedAtSeconds,
                           identity: Self.identity(for: $0.session.faceVideoURL))
        }
        analyze(sources: sources)
    }

    func importExternal(_ url: URL) {
        let accessed = url.startAccessingSecurityScopedResource()
        defer { if accessed { url.stopAccessingSecurityScopedResource() } }
        do {
            let target = root.appending(path: "external-\(UUID().uuidString).mp4")
            try FileManager.default.copyItem(at: url, to: target)
            let source = SwingLabSource(id: "external-\(UUID().uuidString)", captureID: "external", facePath: target.path,
                                        dtlPath: nil, faceRecordingStartedAtSeconds: nil, dtlRecordingStartedAtSeconds: nil,
                                        identity: Self.identity(for: target))
            analyze(sources: [source])
        } catch { self.error = error.localizedDescription }
    }

    func cancel() { task?.cancel(); task = nil; busy = false; progress = "Cancelled; completed results were retained." }

    func labelCurrent(_ label: SwingLabDeveloperLabel, subtype: SwingLabNotSwingSubtype? = nil) {
        guard analyses.indices.contains(selectedAnalysis), analyses[selectedAnalysis].result.candidates.indices.contains(selectedCandidate) else { return }
        let key = analyses[selectedAnalysis].candidateKey(selectedCandidate)
        analyses[selectedAnalysis].labels[key] = label
        if let subtype { analyses[selectedAnalysis].notSwingSubtypes[key] = subtype }
        persist()
        advanceToNextUnlabeled()
    }

    func markMissedSwing() {
        guard analyses.indices.contains(selectedAnalysis) else { return }
        analyses[selectedAnalysis].containsUndetectedSwing = true; persist()
    }

    func validateCurrentBallState() {
        guard analyses.indices.contains(selectedAnalysis),
              analyses[selectedAnalysis].result.candidates.indices.contains(selectedCandidate), task == nil else { return }
        let analysis = analyses[selectedAnalysis]
        let candidate = analysis.result.candidates[selectedCandidate]
        let key = analysis.candidateKey(selectedCandidate)
        busy = true; progress = "Validating ball state in both camera views…"
        task = Task { [weak self] in
            guard let self else { return }
            defer { busy = false; task = nil }
            do {
                ballResults[key] = try await ballValidator.validatePair(source: analysis.source, candidate: candidate)
                progress = "Ball-state validation complete."
            } catch { self.error = error.localizedDescription }
        }
    }

    var currentBallResult: CombinedBallStateValidationResult? {
        guard analyses.indices.contains(selectedAnalysis), analyses[selectedAnalysis].result.candidates.indices.contains(selectedCandidate) else { return nil }
        return ballResults[analyses[selectedAnalysis].candidateKey(selectedCandidate)]
    }

    func advanceToNextUnlabeled() {
        guard !analyses.isEmpty else { return }
        for analysisIndex in selectedAnalysis..<analyses.count {
            let start = analysisIndex == selectedAnalysis ? selectedCandidate + 1 : 0
            guard start < analyses[analysisIndex].result.candidates.count else { continue }
            for candidateIndex in start..<analyses[analysisIndex].result.candidates.count {
                if analyses[analysisIndex].labels[analyses[analysisIndex].candidateKey(candidateIndex)] == nil {
                    selectedAnalysis = analysisIndex; selectedCandidate = candidateIndex; return
                }
            }
        }
    }

    func exportTrainingManifest() throws -> URL {
        var samples: [SwingVerifierSample] = []
        for analysis in analyses {
            for (index, candidate) in analysis.result.candidates.enumerated() {
                let key = analysis.candidateKey(index)
                guard let label = analysis.labels[key] else { continue }
                let included = [.realSwing, .practiceSwing, .notASwing].contains(label)
                let target = label == .notASwing ? "NOT_SWING" : ([.realSwing, .practiceSwing].contains(label) ? "SWING" : nil)
                let digest = SHA256.hash(data: Data(key.utf8)).prefix(12).map { String(format: "%02x", $0) }.joined()
                samples.append(SwingVerifierSample(
                    candidateID: "candidate-\(digest)", captureGroupID: analysis.source.captureID, captureID: analysis.source.captureID,
                    candidateIndex: index, humanLabel: label.rawValue, binaryTarget: target, includedInBinaryV1: included,
                    exclusionReason: included ? nil : "\(label.rawValue) excluded from binary v1",
                    notSwingSubtype: analysis.notSwingSubtypes[key]?.rawValue,
                    candidateStartSeconds: candidate.startSeconds, candidateEndSeconds: candidate.endSeconds,
                    paddedStartSeconds: max(0, candidate.startSeconds - 0.3),
                    paddedEndSeconds: min(analysis.result.sourceDurationSeconds, candidate.endSeconds + 0.5),
                    faceOnPath: analysis.source.facePath, dtlPath: analysis.source.dtlPath,
                    faceRecordingStartedAtSeconds: analysis.source.faceRecordingStartedAtSeconds,
                    dtlRecordingStartedAtSeconds: analysis.source.dtlRecordingStartedAtSeconds,
                    motionScore: candidate.score, detectorVersion: analysis.result.backend, sourceIdentity: analysis.source.identity
                ))
            }
        }
        let manifest = SwingVerifierManifest(schemaVersion: 1, createdAt: ISO8601DateFormatter().string(from: Date()),
                                             frameCountPerIncludedSample: 10, splitUnit: "captureGroupID", samples: samples)
        let url = root.appending(path: "swing-verifier-training-manifest.json")
        let encoder = JSONEncoder(); encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        try encoder.encode(manifest).write(to: url, options: .atomic)
        progress = "Exported \(samples.filter(\.includedInBinaryV1).count) included samples."
        return url
    }

    private func analyze(sources: [SwingLabSource]) {
        guard task == nil else { return }
        busy = true; error = nil
        task = Task { [weak self] in
            guard let self else { return }
            defer { busy = false; task = nil }
            for (offset, source) in sources.enumerated() {
                if Task.isCancelled { return }
                if analyses.contains(where: { $0.source.identity == source.identity && $0.result.backend == "ios-avfoundation-motion-v1" }) { continue }
                progress = "Analyzing \(offset + 1) of \(sources.count): \(source.captureID)"
                do {
                    let result = try await engine.analyze(video: LocalVideo(id: source.id, url: URL(fileURLWithPath: source.facePath),
                                                                            recordingStartedAtSeconds: source.faceRecordingStartedAtSeconds,
                                                                            sourceCameraID: nil))
                    analyses.removeAll { $0.source.id == source.id }
                    analyses.append(SwingLabAnalysis(source: source, result: result, labels: [:], notSwingSubtypes: [:], containsUndetectedSwing: false))
                    persist()
                } catch is CancellationError { return }
                catch { self.error = error.localizedDescription }
            }
            progress = "Analysis complete: \(analyses.reduce(0) { $0 + $1.result.candidates.count }) candidates."
        }
    }

    private func persist() {
        let encoder = JSONEncoder(); encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        try? encoder.encode(analyses).write(to: root.appending(path: "swing-detection-dataset.json"), options: .atomic)
    }

    private static func identity(for url: URL) -> String {
        let values = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
        return "\(url.standardizedFileURL.path)|\(values?.fileSize ?? 0)|\(values?.contentModificationDate?.timeIntervalSince1970 ?? 0)"
    }
}
