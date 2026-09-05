import AVKit
import SwiftUI

struct SwingDetectionLabView: View {
    @ObservedObject var controller: SwingDetectionLabController
    @State private var importing = false
    @State private var exportedURL: URL?
    @State private var notSwingSubtype: SwingLabNotSwingSubtype = .other

    var body: some View {
        List {
            Section("Sources") {
                Button("Import external video") { importing = true }
                Button("Analyze all saved captures") { controller.analyzeAll() }.disabled(controller.busy || controller.captures.isEmpty)
                if controller.busy { Button("Cancel analysis", role: .destructive) { controller.cancel() } }
                ForEach(controller.captures) { capture in
                    HStack {
                        VStack(alignment: .leading) { Text(capture.id); Text(ByteCountFormatter.string(fromByteCount: capture.totalBytes, countStyle: .file)).font(.caption).foregroundStyle(.secondary) }
                        Spacer(); Button("Run Detection") { controller.analyze(capture) }
                    }
                }
            }
            Section("Candidate review") {
                if let analysis = currentAnalysis, let candidate = currentCandidate {
                    Text("\(analysis.source.captureID) • candidate \(controller.selectedCandidate + 1) of \(analysis.result.candidates.count)").fontWeight(.semibold)
                    VideoPlayer(player: AVPlayer(url: URL(fileURLWithPath: analysis.source.facePath))).frame(minHeight: 210)
                    Text(String(format: "%.2f–%.2f s • peak %.2f s • score %.2f", candidate.startSeconds, candidate.endSeconds, candidate.peakMotionSeconds, candidate.score))
                    Button("Validate ball state") { controller.validateCurrentBallState() }.disabled(controller.busy)
                    if let ball = controller.currentBallResult {
                        Text("Ball assessment: \(ball.classification.rawValue) • \(Int(ball.confidence * 100))%")
                        Text(ball.reason).font(.caption).foregroundStyle(ball.conflict ? .orange : .secondary)
                    }
                    Picker("Not-a-swing type", selection: $notSwingSubtype) {
                        ForEach(SwingLabNotSwingSubtype.allCases, id: \.self) { Text($0.title).tag($0) }
                    }
                    ForEach(SwingLabDeveloperLabel.allCases, id: \.self) { label in
                        Button(label.title) { controller.labelCurrent(label, subtype: label == .notASwing ? notSwingSubtype : nil) }
                    }
                    Button("Previous") {
                        controller.selectedCandidate = max(0, controller.selectedCandidate - 1)
                    }.disabled(controller.selectedCandidate == 0)
                    Button("Next / Skip") { controller.advanceToNextUnlabeled() }
                    Button("This video contains an undetected real swing") { controller.markMissedSwing() }
                } else { Text("Analyze a saved or external video to review candidates.").foregroundStyle(.secondary) }
            }
            Section("Training export") {
                Button("Export swing-verifier dataset") { exportedURL = try? controller.exportTrainingManifest() }
                if let exportedURL { ShareLink(item: exportedURL) { Label("Share exported manifest", systemImage: "square.and.arrow.up") } }
            }
            if !controller.progress.isEmpty { Section { Text(controller.progress).font(.footnote) } }
            if let error = controller.error { Section { Text(error).foregroundStyle(.red) } }
        }
        .navigationTitle("Swing Detection Lab")
        .onAppear { controller.refresh() }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.movie]) { result in
            if case .success(let url) = result { controller.importExternal(url) }
        }
    }

    private var currentAnalysis: SwingLabAnalysis? {
        controller.analyses.indices.contains(controller.selectedAnalysis) ? controller.analyses[controller.selectedAnalysis] : nil
    }
    private var currentCandidate: SwingCandidate? {
        guard let analysis = currentAnalysis, analysis.result.candidates.indices.contains(controller.selectedCandidate) else { return nil }
        return analysis.result.candidates[controller.selectedCandidate]
    }
}
