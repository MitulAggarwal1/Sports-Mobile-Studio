import SwiftUI

struct ReviewView: View {
    @StateObject private var model: ReviewViewModel
    @State private var annotations: [VideoAnnotation] = []
    @State private var annotationToolsVisible = false
    @State private var drawingTool: AnnotationKind?
    @State private var drawingColor = RGBAColor.yellow
    @State private var exporting = false
    @State private var exportStatus = ""
    @State private var exportMessage: String?
    private let exporter = ReviewVideoExporter()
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
                    PlayerPanel(role: role, model: model, compact: false, annotations: annotations, drawingTool: drawingTool, drawingColor: drawingColor, onAnnotation: { annotations.append($0) })
                } else {
                    Group {
                        if geometry.size.height > geometry.size.width {
                            VStack(spacing: 1) { playerPanels(compact: true) }
                        } else {
                            HStack(spacing: 1) { playerPanels(compact: geometry.size.width < 650) }
                        }
                    }
                }
                if annotationToolsVisible {
                    AnnotationToolbar(tool: $drawingTool, color: $drawingColor, hasAnnotations: !annotations.isEmpty, onUndo: { _ = annotations.popLast() }, onClear: { annotations.removeAll() }, onResetZoom: model.resetViewport)
                }
                ReviewTransport(model: model, compact: geometry.size.height < 500, annotationToolsVisible: annotationToolsVisible, onAnnotate: { annotationToolsVisible.toggle(); if !annotationToolsVisible { drawingTool = nil } }, onSave: export)
            }
        }
        .background(Color.black.ignoresSafeArea())
        .onDisappear { model.pause() }
        .alert("GolfCam export", isPresented: Binding(get: { exportMessage != nil }, set: { if !$0 { exportMessage = nil } })) {
            Button("OK") { exportMessage = nil }
        } message: { Text(exportMessage ?? "") }
        .overlay {
            if exporting {
                ZStack { Color.black.opacity(0.7).ignoresSafeArea(); ProgressView(exportStatus).padding(24).background(.ultraThinMaterial, in: .rect(cornerRadius: 16)) }
            }
        }
    }

    @ViewBuilder private func playerPanels(compact: Bool) -> some View {
        PlayerPanel(role: .face, model: model, compact: compact, annotations: annotations, drawingTool: drawingTool, drawingColor: drawingColor, onAnnotation: { annotations.append($0) })
        PlayerPanel(role: .dtl, model: model, compact: compact, annotations: annotations, drawingTool: drawingTool, drawingColor: drawingColor, onAnnotation: { annotations.append($0) })
    }

    private func export(_ mode: ReviewExportMode) {
        guard !exporting else { return }
        model.pause(); exporting = true
        Task {
            do {
                try await exporter.export(session: model.session, annotations: annotations, mode: mode) { status in
                    await MainActor.run { exportStatus = status }
                }
                exportMessage = "Saved both \(mode == .annotated ? "annotated" : "original") videos to Photos."
            } catch { exportMessage = "Save failed: \(error.localizedDescription)" }
            exporting = false
        }
    }
}

private struct PlayerPanel: View {
    let role: CameraRole
    @ObservedObject var model: ReviewViewModel
    let compact: Bool
    let annotations: [VideoAnnotation]
    let drawingTool: AnnotationKind?
    let drawingColor: RGBAColor
    let onAnnotation: (VideoAnnotation) -> Void

    var body: some View {
        VStack(spacing: compact ? 4 : 8) {
            ZStack(alignment: .top) {
                UprightPlayerSurface(
                    player: model.player(for: role),
                    zoom: model.zoom[role] ?? 1,
                    onZoom: { model.adjustZoom(role, value: $0) },
                    pan: model.pan[role] ?? .zero,
                    onPan: { model.adjustPan(role, value: $0) },
                    navigationEnabled: drawingTool == nil
                )
                VideoAnnotationLayer(role: role, zoom: model.zoom[role] ?? 1, pan: model.pan[role] ?? .zero, annotations: annotations, tool: drawingTool, color: drawingColor, onAdded: onAnnotation)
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
    let annotationToolsVisible: Bool
    let onAnnotate: () -> Void
    let onSave: (ReviewExportMode) -> Void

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
                Button("Reset zoom", action: model.resetViewport)
                Button(annotationToolsVisible ? "Done drawing" : "Annotate", action: onAnnotate)
                Menu("Save") {
                    Button("Save originals") { onSave(.original) }
                    Button("Save annotated copies") { onSave(.annotated) }
                }
            }.font(.subheadline)
        }
        .padding(.horizontal).padding(.vertical, compact ? 6 : 10)
        .background(.ultraThinMaterial)
    }
}
