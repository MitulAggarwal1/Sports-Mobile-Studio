import AVFoundation
import SwiftUI

struct PostStopSwingView: View {
    let detection: SwingDetectionResult?
    let review: PostStopCandidateReview?
    let error: String?
    let onUse: (Int) -> Void
    let onPrevious: () -> Void
    let onNext: () -> Void
    let onRetry: () -> Void
    let onRaw: () -> Void
    let onDone: () -> Void

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text("Review detected swings").font(.title.bold()).accessibilityAddTraits(.isHeader)
                    if let detection {
                        Text("Raw recording · \(detection.sourceDurationSeconds, specifier: "%.2f") s").foregroundStyle(.secondary)
                    }
                    if let error { Text(error).foregroundStyle(.red) }
                    if detection == nil {
                        ContentUnavailableView("Detection failed", systemImage: "waveform.path.ecg.rectangle", description: Text("The raw recordings are safe."))
                    } else if detection?.candidates.isEmpty == true {
                        ContentUnavailableView("No swing detected", systemImage: "figure.golf", description: Text("Retry detection or review the raw recordings."))
                    } else if let item = review?.current, let review {
                        Text("Candidate \(review.currentIndex + 1) of \(review.items.count)").font(.title2.bold())
                        Text(String(format: "%.2f–%.2f s  •  peak %.2f s  •  score %.2f", item.candidate.startSeconds,
                                    item.candidate.endSeconds, item.candidate.peakMotionSeconds, item.candidate.score))
                            .foregroundStyle(.secondary)
                        Text("Detected swing · \(item.canonicalEndSeconds - item.canonicalStartSeconds, specifier: "%.2f") s").font(.headline)
                        CandidatePairPlayer(preview: item)
                            .id(item.candidateIndex)
                        HStack {
                            Button("Previous", action: onPrevious).disabled(!review.hasPrevious)
                            Spacer()
                            Button("Next", action: onNext).disabled(!review.hasNext)
                        }
                        PrimaryActionButton(title: "Use this swing", systemImage: "scissors", enabled: true) { onUse(item.candidateIndex) }
                    }
                    VStack(alignment: .leading) {
                        Button("Review raw recording", action: onRaw).buttonStyle(.bordered)
                        Button("Retry detection", action: onRetry).buttonStyle(.bordered)
                        Button("Return to camera setup", action: onDone).buttonStyle(.bordered)
                    }
                }
                .padding().frame(maxWidth: 800).frame(maxWidth: .infinity)
            }
            .toolbar(.hidden, for: .navigationBar)
        }
        .preferredColorScheme(.dark)
    }
}

private struct CandidatePairPlayer: View {
    let preview: PostStopCandidatePreview
    @State private var face: AVPlayer
    @State private var dtl: AVPlayer
    @State private var playing = false
    @State private var syncTask: Task<Void, Never>?

    init(preview: PostStopCandidatePreview) {
        self.preview = preview
        _face = State(initialValue: AVPlayer(url: preview.faceOn.url))
        _dtl = State(initialValue: AVPlayer(url: preview.dtl.url))
    }

    var body: some View {
        VStack(spacing: 10) {
            HStack(spacing: 8) {
                player("FACE-ON", face)
                player("DTL", dtl)
            }
            Button(playing ? "Pause" : "Play") { playing ? pause() : play() }
                .buttonStyle(.borderedProminent).frame(maxWidth: .infinity)
        }
        .padding(10).background(GolfCamStyle.panel, in: .rect(cornerRadius: 14))
        .onAppear { seekToStart() }
        .onDisappear { pause(); face.replaceCurrentItem(with: nil); dtl.replaceCurrentItem(with: nil) }
    }

    private func player(_ label: String, _ player: AVPlayer) -> some View {
        VStack(alignment: .leading) {
            Text(label).font(.caption.bold())
            PlayerControllerView(player: player).aspectRatio(16 / 9, contentMode: .fit).clipped()
        }.frame(maxWidth: .infinity)
    }

    private func seekToStart() {
        face.seek(to: CMTime(seconds: preview.faceOn.startSeconds, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
        dtl.seek(to: CMTime(seconds: preview.dtl.startSeconds, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
    }

    private func play() {
        playing = true; face.play(); dtl.play()
        syncTask?.cancel()
        syncTask = Task { @MainActor in
            while !Task.isCancelled, playing {
                let canonical = preview.faceOn.recordingStartedAtSeconds + face.currentTime().seconds
                if canonical >= preview.canonicalEndSeconds {
                    face.pause()
                    dtl.pause()
                    _ = await face.seek(to: CMTime(seconds: preview.faceOn.startSeconds, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
                    guard !Task.isCancelled else { return }
                    _ = await dtl.seek(to: CMTime(seconds: preview.dtl.startSeconds, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
                    guard !Task.isCancelled else { return }
                    face.play()
                    dtl.play()
                } else {
                    let expected = canonical - preview.dtl.recordingStartedAtSeconds
                    if abs(dtl.currentTime().seconds - expected) > 0.08 {
                        _ = await dtl.seek(to: CMTime(seconds: expected, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
                    }
                }
                try? await Task.sleep(for: .milliseconds(100))
            }
        }
    }

    private func pause() {
        playing = false
        syncTask?.cancel()
        syncTask = nil
        face.pause()
        dtl.pause()
        face.currentItem?.cancelPendingSeeks()
        dtl.currentItem?.cancelPendingSeeks()
    }
}
