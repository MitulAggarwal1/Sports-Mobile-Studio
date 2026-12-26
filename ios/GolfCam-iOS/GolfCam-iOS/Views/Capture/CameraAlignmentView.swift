import SwiftUI
import VLCKitSPM

@MainActor
struct CameraAlignmentView: View {
    @State private var sessions = AlignmentSessions()
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    let addresses: CameraURLs
    let settings: GolfCamSettings
    @State private var paused: Set<CameraRole> = []
    @State private var sizes: [CameraRole: CGSize] = [:]
    @State private var showGuides = true
    @State private var leaving = false
    private let configuredSize = CGSize(width: 640, height: 360)

    var body: some View {
        NavigationStack {
            VStack(spacing: 4) {
                if leaving {
                    ProgressView("Releasing camera previews…").frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    GeometryReader { geometry in
                        let width = geometry.size.width, height = geometry.size.height
                        let row = area(in: CGSize(width: width / 2, height: height))
                        let column = area(in: CGSize(width: width, height: height / 2))
                        let layout = row >= column ? AnyLayout(HStackLayout(spacing: 2)) : AnyLayout(VStackLayout(spacing: 2))
                        layout {
                            ForEach(CameraRole.allCases) { role in
                                AlignmentPreview(role: role, connection: role == .face ? sessions.face : sessions.dtl,
                                    source: addresses.previewURL(for: role, mode: settings.operatingMode),
                                    rotation: settings.previewRotation(for: role), paused: paused.contains(role) || scenePhase != .active,
                                    showGuides: showGuides, size: sizes[role], onSize: { size in
                                        if sizes[role] != size { sizes[role] = size }
                                    }, togglePause: {
                                        if paused.contains(role) { paused.remove(role) } else { paused.insert(role) }
                                    })
                            }
                        }
                    }
                }
                HStack {
                    Button(paused.count == 2 ? "Resume both" : "Pause both") {
                        paused = paused.count == 2 ? [] : Set(CameraRole.allCases)
                    }
                    Spacer()
                    Button("Ready to record", action: releaseAndDismiss)
                        .buttonStyle(.borderedProminent).tint(GolfCamStyle.green)
                }.padding(.horizontal).disabled(leaving)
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

    private func area(in panel: CGSize) -> CGFloat {
        CameraRole.allCases.reduce(0) { total, role in
            let available = CGSize(width: panel.width, height: max(0, panel.height - 48))
            let size = PreviewGeometry.fitted(video: sizes[role] ?? configuredSize, rotation: settings.previewRotation(for: role), inside: available)
            return total + size.width * size.height
        }
    }

    private func releaseAndDismiss() {
        guard !leaving else { return }
        leaving = true
        Task {
            await sessions.release()
            dismiss()
        }
    }
}

private struct AlignmentPreview: View {
    let role: CameraRole
    let connection: PreviewConnection
    let source: URL?
    let rotation: Int
    let paused: Bool
    let showGuides: Bool
    let size: CGSize?
    let onSize: (CGSize) -> Void
    let togglePause: () -> Void
    @State private var status = PreviewStatus.connecting
    @State private var detail = ""
    @State private var refreshID = UUID()
    @State private var diagnostics = false

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 3) {
                VStack(alignment: .leading) {
                    Text(role.shortTitle).font(.headline)
                    Text(paused ? "Paused" : source == nil ? "No address" : status.rawValue)
                        .foregroundStyle(!paused && status == .live ? GolfCamStyle.green : Color.primary)
                        .font(.caption)
                }
                Spacer()
                Menu {
                    Button(paused ? "Resume" : "Pause", action: togglePause)
                    Button("Retry this camera") { retry() }.disabled(paused || source == nil)
                    Button("Connection details") { diagnostics = true }
                } label: { Image(systemName: "ellipsis.circle").frame(width: 44, height: 44) }
                .accessibilityLabel("\(role.title) preview controls")
            }.padding(.horizontal, 5)
            GeometryReader { geo in
                if let source, !paused {
                    let turned = rotation % 180 != 0
                    let fitted = size.map { PreviewGeometry.fitted(video: $0, rotation: rotation, inside: geo.size) } ?? geo.size
                    ZStack {
                        PreviewSurface(connection: connection, url: source, onSize: onSize) { state, message in
                            status = state
                            detail = message
                        }
                        .id(source)
                        .id(refreshID)
                        .frame(width: turned ? fitted.height : fitted.width, height: turned ? fitted.width : fitted.height)
                        .rotationEffect(.degrees(Double(rotation)))
                        if showGuides && size != nil && status == .live {
                            AlignmentGuides(role: role).frame(width: fitted.width, height: fitted.height).allowsHitTesting(false)
                        }
                    }.position(x: geo.size.width / 2, y: geo.size.height / 2)
                }
            }.frame(maxWidth: .infinity, maxHeight: .infinity).clipped().background(.black)
        }
        .onChange(of: paused) { _, paused in
            if paused { connection.stop() }
            status = .connecting
            detail = ""
        }
        .sheet(isPresented: $diagnostics) {
            NavigationStack {
                Form {
                    Text(source?.absoluteString ?? "No verified camera address. Scan again.")
                    if source?.scheme == "rtsp" { Text("H.264 · RTP and RTCP over one TCP connection") }
                    Text(paused ? "Paused" : detail.isEmpty ? status.rawValue : detail)
                    if let size { Text("\(Int(size.width)) × \(Int(size.height)) · \(rotation)°") }
                    Text(role == .face ? "Keep your body, club and feet inside the guide." : "Keep your body and club inside the guide.")
                    Button("Retry this camera") { retry() }.disabled(paused || source == nil)
                }.navigationTitle(role.title)
                .toolbar { Button("Done") { diagnostics = false } }
            }.presentationDetents([.medium, .large])
        }
    }

    private func retry() {
        status = .connecting
        detail = ""
        refreshID = UUID()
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
    }
}

private struct PreviewSurface: UIViewRepresentable {
    let connection: PreviewConnection
    let url: URL
    let onSize: @MainActor (CGSize) -> Void
    let report: @MainActor (PreviewStatus, String) -> Void

    func makeUIView(context: Context) -> PreviewDrawable {
        let view = PreviewDrawable()
        let owner = UUID()
        view.backgroundColor = .black
        view.contentMode = .scaleAspectFit
        view.onAttachment = { [weak view] attached in
            guard let view, attached else { connection.stop(owner: owner); return }
            connection.connect(owner: owner, rtsp: url.scheme == "rtsp", make: { engine in
                if url.scheme == "rtsp", engine == .native,
                   let native = CameraRTSPPlayback(url: url, view: view, onSize: onSize) {
                    return native
                }
                return VLCPlayback(url: url, view: view, software: engine == .software, onSize: onSize)
            }, report: report)
        }
        return view
    }

    func updateUIView(_ view: PreviewDrawable, context: Context) {}

    static func dismantleUIView(_ view: PreviewDrawable, coordinator: ()) {
        view.onAttachment?(false)
        view.onAttachment = nil
    }
}

private final class PreviewDrawable: UIImageView {
    var onAttachment: ((Bool) -> Void)?
    private var attached = false

    override func didMoveToWindow() { super.didMoveToWindow(); updateAttachment() }
    override func layoutSubviews() { super.layoutSubviews(); updateAttachment() }

    private func updateAttachment() {
        let ready = window != nil && !bounds.isEmpty
        guard ready != attached else { return }
        attached = ready
        onAttachment?(ready)
    }
}

@MainActor
private final class VLCPlayback: PreviewPlayback {
    private let player = VLCMediaPlayer()
    private let media: VLCMedia
    private let onSize: (CGSize) -> Void
    private var lastSize = CGSize.zero

    init(url: URL, view: UIView, software: Bool, onSize: @escaping (CGSize) -> Void) {
        self.onSize = onSize
        media = VLCMedia(url: url)
        media.addOption(":network-caching=250")
        if url.scheme == "rtsp" { media.addOption(":rtsp-tcp") }
        if software {
            media.addOption(":codec=avcodec,none")
            media.addOption(":avcodec-hw=none")
        }
        player.drawable = view
        player.media = media
        player.currentAudioTrackIndex = -1
    }

    func start() { player.play() }

    func sample() -> PreviewSample {
        let size = player.videoSize
        if size.width > 0 && size.height > 0 && size != lastSize {
            lastSize = size
            onSize(size)
        }
        let stats = media.statistics
        let state: String
        switch player.state {
        case .opening: state = "opening"
        case .buffering: state = "buffering"
        case .playing: state = "playing"
        case .error: state = "VLC error"
        case .ended: state = "ended"
        default: state = "VLC state \(player.state.rawValue)"
        }
        return PreviewSample(displayedFrames: Int(stats.displayedPictures),
                             buffering: player.state == .buffering || player.state == .playing,
                             failed: player.state == .error || player.state == .ended,
                             bytes: max(Int(stats.readBytes), Int(stats.demuxReadBytes)),
                             decoded: Int(stats.decodedVideo), state: state)
    }

    func stop() -> Task<Void, Never>? {
        player.stop()
        player.drawable = nil
        player.media = nil
        return nil
    }
}
