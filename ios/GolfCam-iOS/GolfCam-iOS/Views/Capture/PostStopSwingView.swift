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
    @StateObject private var model: ReviewViewModel

    init(preview: PostStopCandidatePreview) {
        let session = GolfSession(id: preview.id, faceVideoURL: preview.faceOn.url, dtlVideoURL: preview.dtl.url,
                                  faceRecordingStartedAtSeconds: preview.faceOn.recordingStartedAtSeconds,
                                  dtlRecordingStartedAtSeconds: preview.dtl.recordingStartedAtSeconds)
        _model = StateObject(wrappedValue: ReviewViewModel(session: session, loop: preview.faceOn.startSeconds...preview.faceOn.endSeconds))
    }

    var body: some View {
        VStack(spacing: 10) {
            HStack(spacing: 8) {
                ForEach(CameraRole.allCases) { role in
                    VStack(alignment: .leading) {
                        Text(role.shortTitle).font(.caption.bold())
                        PlayerControllerView(player: model.player(for: role)).aspectRatio(16 / 9, contentMode: .fit).clipped()
                    }.frame(maxWidth: .infinity)
                }
            }
            Button(model.isPlaying ? "Pause" : "Play", action: model.togglePlayback)
                .disabled(model.timeline == nil)
                .buttonStyle(.borderedProminent).frame(maxWidth: .infinity)
            if let error = model.playbackError { Text(error).font(.caption) }
        }
        .padding(10).background(GolfCamStyle.panel, in: .rect(cornerRadius: 14))
        .task { await model.prepare() }
        .onDisappear { model.pause() }
    }
}
