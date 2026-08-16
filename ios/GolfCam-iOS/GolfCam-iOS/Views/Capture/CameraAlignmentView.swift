import SwiftUI
import VLCKitSPM

struct CameraAlignmentView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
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
                    HStack {
                        Button { refreshID = UUID() } label: { Label("Refresh", systemImage: "arrow.clockwise") }
                            .disabled(paused)
                        Button { paused.toggle() } label: { Label(paused ? "Resume" : "Pause", systemImage: paused ? "play.fill" : "pause.fill") }
                        Spacer()
                        Button(action: releaseAndDismiss) { Label(leaving ? "Releasing…" : "Ready to Record", systemImage: "checkmark.circle.fill") }
                            .buttonStyle(.borderedProminent).tint(GolfCamStyle.green)
                            .disabled(leaving)
                    }
                    .padding().background(.ultraThinMaterial)
                }
            }
            .navigationTitle("Camera Alignment")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Back", action: releaseAndDismiss).disabled(leaving) }
                ToolbarItem(placement: .primaryAction) { Toggle("Show guides", isOn: $showGuides) }
            }
        }
        .preferredColorScheme(.dark)
        .onChange(of: scenePhase) { _, phase in if !leaving { paused = phase != .active } }
    }

    @ViewBuilder private var previews: some View {
        ForEach(CameraRole.allCases) { role in
            AlignmentPreview(
                role: role,
                source: previewURL(role),
                rotation: settings.previewRotation(for: role),
                paused: paused,
                showGuides: showGuides,
                refreshID: refreshID
            )
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func previewURL(_ role: CameraRole) -> URL? {
        if settings.operatingMode == .demo {
            return URL(string: "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4")
        }
        guard let control = settings.url(for: role), let host = control.host else { return nil }
        var components = URLComponents()
        components.scheme = "rtsp"
        components.host = host
        components.port = 8554
        components.path = "/preview"
        return components.url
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

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text(role.title).font(.headline)
                Spacer()
                Text(paused ? "PAUSED" : source == nil ? "UNAVAILABLE" : "LIVE")
                    .font(.caption.bold()).foregroundStyle(paused ? .secondary : source == nil ? .red : GolfCamStyle.green)
            }.padding(10).background(.ultraThinMaterial)
            ZStack {
                if let source {
                    VLCPreviewSurface(url: source, paused: paused, refreshID: refreshID)
                        .rotationEffect(.degrees(Double(rotation)))
                        .aspectRatio(rotation == 90 || rotation == 270 ? 9 / 16 : 16 / 9, contentMode: .fit)
                } else {
                    ContentUnavailableView("No live preview", systemImage: "video.slash")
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
    let paused: Bool
    let refreshID: UUID

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> UIView {
        let view = UIView(); view.backgroundColor = .black
        context.coordinator.attach(to: view, url: url, refreshID: refreshID)
        return view
    }

    func updateUIView(_ view: UIView, context: Context) {
        context.coordinator.attach(to: view, url: url, refreshID: refreshID)
        paused ? context.coordinator.player.pause() : context.coordinator.player.play()
    }

    static func dismantleUIView(_ view: UIView, coordinator: Coordinator) { coordinator.player.stop() }

    final class Coordinator {
        let player = VLCMediaPlayer()
        private var currentURL: URL?
        private var currentRefreshID: UUID?

        func attach(to view: UIView, url: URL, refreshID: UUID) {
            player.drawable = view
            guard currentURL != url || currentRefreshID != refreshID else { return }
            player.stop()
            let media = VLCMedia(url: url)
            media.addOption(":network-caching=250")
            media.addOption(":rtsp-tcp")
            player.media = media
            player.currentAudioTrackIndex = -1
            player.play()
            currentURL = url
            currentRefreshID = refreshID
        }
    }
}
