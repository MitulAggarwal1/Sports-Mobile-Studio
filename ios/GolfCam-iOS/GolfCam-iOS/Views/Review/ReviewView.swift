import SwiftUI

struct ReviewView: View {
    @StateObject private var model: ReviewViewModel
    let onDone: () -> Void

    init(session: GolfSession, onDone: @escaping () -> Void) {
        _model = StateObject(wrappedValue: ReviewViewModel(session: session))
        self.onDone = onDone
    }

    var body: some View {
        GeometryReader { geometry in
            VStack(spacing: 0) {
                GolfCamHeader(
                    title: "Swing Review",
                    leading: { model.pause(); onDone() },
                    trailing: AnyView(
                        Button {
                            model.maximised = nil
                        } label: {
                            Label("Split view", systemImage: "rectangle.split.2x1")
                        }.opacity(model.maximised == nil ? 0 : 1)
                    )
                )
                if let role = model.maximised {
                    PlayerPanel(role: role, model: model, compact: false)
                } else {
                    HStack(spacing: 1) {
                        PlayerPanel(role: .face, model: model, compact: geometry.size.width < 650)
                        PlayerPanel(role: .dtl, model: model, compact: geometry.size.width < 650)
                    }
                }
                ReviewTransport(model: model, compact: geometry.size.height < 500)
            }
        }
        .background(Color.black.ignoresSafeArea())
        .onDisappear { model.pause() }
    }
}

private struct PlayerPanel: View {
    let role: CameraRole
    @ObservedObject var model: ReviewViewModel
    let compact: Bool

    var body: some View {
        VStack(spacing: compact ? 4 : 8) {
            ZStack(alignment: .top) {
                UprightPlayerSurface(
                    player: model.player(for: role),
                    zoom: model.zoom[role] ?? 1,
                    onZoom: { model.adjustZoom(role, value: $0) }
                )
                HStack {
                    Text(role.title).font(.caption.bold()).padding(.horizontal, 9).padding(.vertical, 5).background(.black.opacity(0.65), in: .capsule)
                    Spacer()
                    Button { model.maximised = role } label: { Image(systemName: "arrow.up.left.and.arrow.down.right") }
                        .padding(8).background(.black.opacity(0.65), in: .circle)
                        .accessibilityLabel("Maximise \(role.title)")
                }.padding(8)
            }
            Slider(
                value: Binding(get: { model.positions[role] ?? 0 }, set: { model.seek(role: role, seconds: $0) }),
                in: 0...max(0.01, model.durations[role] ?? 0.01)
            ).tint(GolfCamStyle.green).padding(.horizontal, 8)
            HStack {
                Text(time(model.positions[role] ?? 0)).monospacedDigit()
                Spacer()
                if compact {
                    Button { model.markImpact(role) } label: { Image(systemName: "scope") }
                        .accessibilityLabel(model.impactMarkers[role] == nil ? "Set impact" : "Impact set")
                } else {
                    Button { model.markImpact(role) } label: {
                        Label(model.impactMarkers[role] == nil ? "Impact" : "Impact set", systemImage: "scope")
                    }
                }
                Spacer()
                Text(time(model.durations[role] ?? 0)).monospacedDigit()
            }.font(.caption).padding(.horizontal, 8)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color.white.opacity(0.035))
    }

    private func time(_ seconds: Double) -> String {
        String(format: "%d:%02d.%02d", Int(seconds) / 60, Int(seconds) % 60, Int((seconds * 100).truncatingRemainder(dividingBy: 100)))
    }
}

private struct ReviewTransport: View {
    @ObservedObject var model: ReviewViewModel
    let compact: Bool

    var body: some View {
        VStack(spacing: 8) {
            HStack(spacing: compact ? 12 : 22) {
                Button { model.restart() } label: { Label("Start", systemImage: "backward.end.fill") }
                Button { model.step(-1) } label: { Label("Previous frame", systemImage: "backward.frame.fill") }.labelStyle(.iconOnly)
                Button { model.togglePlayback() } label: {
                    Image(systemName: model.isPlaying ? "pause.fill" : "play.fill").font(.title2).frame(width: 38)
                }.accessibilityLabel(model.isPlaying ? "Pause both" : "Play both")
                Button { model.step(1) } label: { Label("Next frame", systemImage: "forward.frame.fill") }.labelStyle(.iconOnly)
                Menu {
                    ForEach([0.25, 0.5, 1.0], id: \.self) { speed in
                        Button("\(speed, specifier: "%g")×") { model.setRate(Float(speed)) }
                    }
                } label: { Text("\(Double(model.playbackRate), specifier: "%g")×").monospacedDigit() }
            }
            HStack(spacing: 18) {
                Toggle("Linked sliders", isOn: $model.linked).toggleStyle(.switch)
                Button("Sync impacts") { model.synchronize() }
                    .disabled(model.impactMarkers[.face] == nil || model.impactMarkers[.dtl] == nil)
                Button("Reset zoom") {
                    model.adjustZoom(.face, value: 1); model.adjustZoom(.dtl, value: 1)
                }
            }.font(.subheadline)
        }
        .padding(.horizontal).padding(.vertical, compact ? 6 : 10)
        .background(.ultraThinMaterial)
    }
}
