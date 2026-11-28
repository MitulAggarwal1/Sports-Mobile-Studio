import SwiftUI
import VLCKitSPM

struct CameraAlignmentView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    let addresses: CameraURLs
    let settings: GolfCamSettings
    @State private var paused = false
    @State private var showGuides = true
    @State private var refreshID = UUID()
    @State private var leaving = false

    var body: some View {
        NavigationStack {
            GeometryReader { geometry in
                Group {
                    if leaving {
                        ProgressView("Releasing camera previews…").frame(maxWidth: .infinity, maxHeight: .infinity)
                    } else if geometry.size.height > geometry.size.width {
                        VStack(spacing: 1) { previews }
                    } else {
                        HStack(spacing: 1) { previews }
                    }
                }
                .safeAreaInset(edge: .bottom) {
                    ViewThatFits(in: .horizontal) {
                        HStack { playbackButtons; releaseButton }
                        VStack { HStack { playbackButtons }; releaseButton }
                    }
                    .padding().background(.ultraThinMaterial)
                }
            }
            .navigationTitle("Alignment")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Back", action: releaseAndDismiss).disabled(leaving) }
                ToolbarItem(placement: .primaryAction) { Button { showGuides.toggle() } label: { Label("Toggle guides", systemImage: "viewfinder") } }
            }
        }
        .interactiveDismissDisabled()
        .preferredColorScheme(.dark)
    }

    @ViewBuilder private var previews: some View {
        ForEach(CameraRole.allCases) { role in
            AlignmentPreview(
                role: role,
                source: addresses.previewURL(for: role, mode: settings.operatingMode),
                rotation: settings.previewRotation(for: role),
                paused: paused || scenePhase != .active,
                showGuides: showGuides,
                refreshID: refreshID
            )
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    @ViewBuilder private var playbackButtons: some View {
        Button { refreshID = UUID() } label: { Label("Retry", systemImage: "arrow.clockwise") }.disabled(paused || leaving)
        Button { paused.toggle() } label: { Label(paused ? "Resume" : "Pause", systemImage: paused ? "play.fill" : "pause.fill") }.disabled(leaving)
    }

    private var releaseButton: some View {
        Button(leaving ? "Releasing…" : "Ready to record", action: releaseAndDismiss)
            .buttonStyle(.borderedProminent).tint(GolfCamStyle.green).disabled(leaving)
    }

    private func releaseAndDismiss() {
        guard !leaving else { return }
        leaving = true
        paused = true
        Task {
            try? await Task.sleep(for: .seconds(settings.operatingMode == .rest ? 11 : 0))
            dismiss()
        }
    }
}

private struct AlignmentPreview: View {
    let role: CameraRole
    let source: URL?
    let rotation: Int
    let paused: Bool
    let showGuides: Bool
    let refreshID: UUID

    @State private var status = PreviewStatus.connecting
    @State private var detail = ""

    var body: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 2) {
                Text(role.title).font(.headline)
                Text(paused ? "Paused" : source == nil ? PreviewStatus.unavailable.rawValue : status.rawValue)
                    .font(.caption.bold()).foregroundStyle(!paused && status == .live ? GolfCamStyle.green : Color.primary)
                if let source {
                    Text(source.scheme == "rtsp" ? source.absoluteString : "Demo video").font(.caption2)
                    if !paused && !detail.isEmpty { Text(detail).font(.caption) }
                } else {
                    Text("No verified REST address. Scan again.").font(.caption)
                }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(6)
            ZStack {
                if let source, !paused {
                    GeometryReader { geometry in
                        let turned = rotation == 90 || rotation == 270
                        VLCPreviewSurface(url: source) { state, message in
                            if status != state { status = state }
                            if detail != message { detail = message }
                        }
                        .id(refreshID)
                        .frame(width: turned ? geometry.size.height : geometry.size.width,
                               height: turned ? geometry.size.width : geometry.size.height)
                        .rotationEffect(.degrees(Double(rotation)))
                        .position(x: geometry.size.width / 2, y: geometry.size.height / 2)
                    }
                }
                if showGuides { AlignmentGuides(role: role).allowsHitTesting(false) }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity).background(.black).clipped()
        }
    }
}

private struct AlignmentGuides: View {
    let role: CameraRole
    var body: some View {
        Canvas { context, size in
            let color = GolfCamStyle.green.opacity(0.85)
            let inset = min(size.width, size.height) * 0.08
            let safe = CGRect(x: inset, y: inset, width: size.width - inset * 2, height: size.height - inset * 2)
            context.stroke(Path(roundedRect: safe, cornerRadius: 12), with: .color(color), lineWidth: 2)
            var center = Path(); center.move(to: CGPoint(x: size.width / 2, y: safe.minY)); center.addLine(to: CGPoint(x: size.width / 2, y: safe.maxY))
            context.stroke(center, with: .color(color.opacity(0.8)), lineWidth: 1.5)
            if role == .face {
                var feet = Path(); feet.move(to: CGPoint(x: safe.minX, y: safe.maxY - safe.height * 0.12)); feet.addLine(to: CGPoint(x: safe.maxX, y: safe.maxY - safe.height * 0.12))
                context.stroke(feet, with: .color(color), lineWidth: 2)
            }
        }
        .overlay(alignment: .bottom) {
            Text(role == .face ? "Keep full body, club and feet inside the guide" : "Keep body and club inside the guide")
                .font(.caption).padding(6).background(.black.opacity(0.65), in: .capsule).padding()
        }
    }
}

private struct VLCPreviewSurface: UIViewRepresentable {
    let url: URL
    let report: @MainActor (PreviewStatus, String) -> Void

    func makeCoordinator() -> PreviewConnection { PreviewConnection() }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.backgroundColor = .black
        context.coordinator.connect(make: { VLCPlayback(url: url, view: view) }, report: report)
        return view
    }

    func updateUIView(_ view: UIView, context: Context) {}

    static func dismantleUIView(_ view: UIView, coordinator: PreviewConnection) { coordinator.stop() }
}

@MainActor
private final class VLCPlayback: PreviewPlayback {
    private let player = VLCMediaPlayer()
    private let media: VLCMedia

    init(url: URL, view: UIView) {
        media = VLCMedia(url: url)
        media.addOption(":network-caching=250")
        if url.scheme == "rtsp" { media.addOption(":rtsp-tcp") }
        player.drawable = view
        player.media = media
        player.currentAudioTrackIndex = -1
    }

    func start() { player.play() }

    func sample() -> PreviewSample {
        PreviewSample(displayedFrames: Int(media.statistics.displayedPictures),
                      buffering: player.state == .buffering || player.state == .playing,
                      failed: player.state == .error || player.state == .ended)
    }

    func stop() {
        player.stop()
        player.drawable = nil
    }
}
