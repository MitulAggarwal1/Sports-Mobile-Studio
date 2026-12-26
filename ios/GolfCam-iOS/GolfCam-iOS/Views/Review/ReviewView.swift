import SwiftUI

struct ReviewView: View {
    let media: ReviewMedia
    let onDone: () -> Void
    @State private var showSwing: Bool
    @State private var rawAnnotations: [VideoAnnotation] = []
    @State private var swingAnnotations: [VideoAnnotation] = []

    init(media: ReviewMedia, onDone: @escaping () -> Void) {
        self.media = media
        self.onDone = onDone
        _showSwing = State(initialValue: media.swing != nil)
    }

    var body: some View {
        let session = media.session(showSwing: showSwing)
        ReviewPlayback(session: session, annotations: showSwing ? $swingAnnotations : $rawAnnotations,
                       title: showSwing ? "Detected swing" : "Raw recording",
                       duration: showSwing ? media.swingDuration : media.originalDuration,
                       originalDuration: showSwing ? media.originalDuration : nil,
                       switchTitle: media.swing == nil ? nil : (showSwing ? "Review raw recording" : "Review detected swing"),
                       onSwitch: { showSwing.toggle() }, onDone: onDone)
            .id(showSwing)
    }
}

private struct ReviewPlayback: View {
    @StateObject private var model: ReviewViewModel
    @Binding var annotations: [VideoAnnotation]
    let title: String
    let duration: Double?
    let originalDuration: Double?
    let switchTitle: String?
    let onSwitch: () -> Void
    @State private var transportOptions = false
    @State private var annotationToolsVisible = false
    @State private var drawingTool: AnnotationKind?
    @State private var drawingColor = RGBAColor.yellow
    @State private var exporting = false
    @State private var exportStatus = ""
    @State private var exportMessage: String?
    private let exporter = ReviewVideoExporter()
    let onDone: () -> Void

    init(session: GolfSession, annotations: Binding<[VideoAnnotation]>, title: String, duration: Double?,
         originalDuration: Double?, switchTitle: String?, onSwitch: @escaping () -> Void, onDone: @escaping () -> Void) {
        self._annotations = annotations
        self.title = title
        self.duration = duration
        self.originalDuration = originalDuration
        self.switchTitle = switchTitle
        self.onSwitch = onSwitch
        _model = StateObject(wrappedValue: ReviewViewModel(session: session))
        self.onDone = onDone
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button { model.pause(); onDone() } label: { Image(systemName: "chevron.left").frame(width: 44, height: 44) }
                    .accessibilityLabel("Back")
                VStack(alignment: .leading) {
                    Text(title).font(.headline)
                    if let value = duration ?? model.durations[.face], value > 0 {
                        Text("\(value, specifier: "%.2f") s").font(.caption).monospacedDigit()
                    }
                }
                Spacer()
                Button(model.timingLabel) { transportOptions = true }.font(.caption)
                    .accessibilityHint("Shows synchronization measurements")
                if let switchTitle {
                    Menu {
                        Button(switchTitle) { model.pause(); onSwitch() }
                        if let originalDuration { Text("Raw recording · \(originalDuration, specifier: "%.2f") s") }
                    } label: { Label("Source", systemImage: "rectangle.stack").fixedSize() }
                }
            }.padding(.horizontal, 8)
            if let role = model.maximised {
                panel(role)
            } else {
                HStack(spacing: 2) { panel(.face); panel(.dtl) }
            }
            if annotationToolsVisible {
                AnnotationToolbar(tool: $drawingTool, color: $drawingColor, hasAnnotations: !annotations.isEmpty, onUndo: { _ = annotations.popLast() }, onClear: { annotations.removeAll() }, onResetZoom: model.resetViewport)
            }
            ReviewTransport(model: model, options: { transportOptions = true })
        }
        .background(Color.black.ignoresSafeArea())
        .sheet(isPresented: $transportOptions) {
            NavigationStack {
                Form {
                    Section("Playback") {
                        Toggle("Linked sliders", isOn: $model.linked)
                        ForEach(CameraRole.allCases) { role in
                            Button("Mark \(role.shortTitle) impact") { model.markImpact(role) }
                        }
                        Button("Sync impacts") { model.synchronize() }
                            .disabled(model.impactMarkers.count < 2)
                        if model.correction != nil { Button("Restore automatic timing") { model.resetCorrection() } }
                    }
                    Section("Synchronization") {
                        Text(model.timingDescription)
                        let timing = model.session.captureTiming
                        LabeledContent("Automatic timing source", value: timing?.selected.source.rawValue ?? "Unavailable")
                        ForEach(CameraRole.allCases) { role in
                            let stamp = role == .face ? timing?.faceRecordingStartedAtSeconds : timing?.dtlRecordingStartedAtSeconds
                            LabeledContent("\(role.shortTitle) launch (Unix s)", value: stamp.map { String(format: "%.6f", $0) } ?? "Unavailable")
                        }
                        LabeledContent("Camera launch Δ (FO − DTL)", value: offset(timing?.launchOffset))
                        LabeledContent("First-frame Δ (FO − DTL)", value: offset(timing?.firstFrameOffset))
                        if let low = timing?.observedOffsetLow, let high = timing?.observedOffsetHigh {
                            LabeledContent("Phone launch range", value: "\(offset(low)) … \(offset(high))")
                        }
                        LabeledContent("Media origin Δ", value: offset(model.session.mediaOffset))
                        LabeledContent("Applied DTL seek offset", value: model.linked ? offset(model.timeline?.offset) : "Independent")
                        ForEach(CameraRole.allCases) { role in
                            LabeledContent(role.shortTitle, value: model.rates[role].map { String(format: "%.2f fps", $0) } ?? "Frame rate unavailable")
                        }
                        Text("Clock agreement between cameras is unverified. Phone observations cover encoder launch only. Frame stepping uses video sample times when available.")
                    }
                    Section("Editing") {
                        Button(annotationToolsVisible ? "Finish annotation" : "Annotate") {
                            annotationToolsVisible.toggle()
                            if !annotationToolsVisible { drawingTool = nil }
                            transportOptions = false
                        }
                        Button("Reset zoom", action: model.resetViewport)
                    }
                    Section("Save to Photos") {
                        Button("Save both videos") { transportOptions = false; export(.original) }
                        Button("Save annotated copies") { transportOptions = false; export(.annotated) }
                    }
                }
                .navigationTitle("Review controls").navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("Done") { transportOptions = false } }
            }.presentationDetents([.medium, .large])
        }
        .task { await model.prepare() }
        .onDisappear { model.pause() }
        .overlay(alignment: .top) {
            if let error = model.playbackError { Text(error).font(.caption).padding(5).background(.regularMaterial) }
        }
        .alert("GolfCam export", isPresented: Binding(get: { exportMessage != nil }, set: { if !$0 { exportMessage = nil } })) {
            Button("OK") { exportMessage = nil }
        } message: { Text(exportMessage ?? "") }
        .overlay {
            if exporting {
                ZStack { Color.black.opacity(0.7).ignoresSafeArea(); ProgressView(exportStatus).padding(24).background(.ultraThinMaterial, in: .rect(cornerRadius: 16)) }
            }
        }
    }

    private func panel(_ role: CameraRole) -> some View {
        PlayerPanel(role: role, model: model, annotations: annotations, drawingTool: drawingTool,
                    drawingColor: drawingColor, onAnnotation: { annotations.append($0) })
    }

    private func offset(_ value: Double?) -> String {
        value.map { String(format: "%+.3f ms", $0 * 1000) } ?? "Unavailable"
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
    @Environment(\.dynamicTypeSize) private var typeSize
    let role: CameraRole
    @ObservedObject var model: ReviewViewModel
    let annotations: [VideoAnnotation]
    let drawingTool: AnnotationKind?
    let drawingColor: RGBAColor
    let onAnnotation: (VideoAnnotation) -> Void

    var body: some View {
        VStack(spacing: 2) {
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
                    Text(role.shortTitle).font(.caption.bold()).padding(.horizontal, 9).padding(.vertical, 5).background(.black.opacity(0.65), in: .capsule)
                    Spacer()
                    Button { model.maximised = model.maximised == nil ? role : nil } label: {
                        Image(systemName: model.maximised == nil ? "arrow.up.left.and.arrow.down.right" : "rectangle.split.2x1")
                            .frame(width: 44, height: 44)
                    }
                        .background(.black.opacity(0.65), in: .circle)
                        .accessibilityLabel(model.maximised == nil ? "Expand \(role.title)" : "Show both angles")
                }.padding(8)
            }
            Slider(
                value: Binding(get: { model.positions[role] ?? 0 }, set: { model.seek(role: role, seconds: $0) }),
                in: 0...max(0.01, model.durations[role] ?? 0.01)
            ).accessibilityLabel("\(role.title) position").tint(GolfCamStyle.green).padding(.horizontal, 8)
            let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 0)) : AnyLayout(HStackLayout())
            layout {
                Text(time(model.positions[role] ?? 0)).monospacedDigit()
                if !typeSize.isAccessibilitySize { Spacer() }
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
    let options: () -> Void

    var body: some View {
        HStack(spacing: 0) {
            control("Start", "backward.end.fill", model.restart)
            control("Previous frame", "backward.frame.fill") { model.step(-1) }
            control(model.isPlaying ? "Pause" : "Play", model.isPlaying ? "pause.fill" : "play.fill", model.togglePlayback)
                .disabled(model.linked && model.timeline == nil)
            control("Next frame", "forward.frame.fill") { model.step(1) }
            Menu {
                ForEach([0.25, 0.5, 1.0], id: \.self) { speed in
                    Button("\(speed, specifier: "%g")×") { model.setRate(Float(speed)) }
                }
            } label: {
                Text("\(Double(model.playbackRate), specifier: "%g")×").fixedSize().frame(minWidth: 44, minHeight: 44)
            }.accessibilityLabel("Playback speed")
            control("Review controls", "slider.horizontal.3", options)
        }.frame(maxWidth: .infinity).background(.ultraThinMaterial)
    }

    private func control(_ title: String, _ image: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) { Image(systemName: image).frame(minWidth: 44, minHeight: 44) }
            .accessibilityLabel(title)
    }
}
