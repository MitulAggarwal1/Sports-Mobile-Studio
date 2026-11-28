import SwiftUI

struct CameraSetupView: View {
    @Environment(\.dismiss) private var dismiss
    @StateObject private var model: CameraSetupViewModel
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var confirmDiscard = false

    init(settings: GolfCamSettings) {
        _model = StateObject(wrappedValue: CameraSetupViewModel(settings: settings))
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                Group {
                    if sizeClass == .regular && !typeSize.isAccessibilitySize {
                        HStack(alignment: .top, spacing: 16) { cards }
                    } else { VStack(spacing: 16) { cards } }
                }
                .padding()
            }
            .navigationTitle("Camera Setup")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { model.hasUnsavedChanges ? (confirmDiscard = true) : dismiss() }
                }
            }
            .confirmationDialog("Discard unsaved camera settings?", isPresented: $confirmDiscard) {
                Button("Discard", role: .destructive) { dismiss() }
                Button("Keep editing", role: .cancel) {}
            } message: { Text("Changes that have not been saved to a camera will be lost.") }
            .task { model.loadAll() }
        }
        .preferredColorScheme(.dark)
    }

    @ViewBuilder private var cards: some View {
        ForEach(CameraRole.allCases) { role in
            CameraConfigCard(role: role, model: model).frame(maxWidth: 520)
        }
    }
}

private struct CameraConfigCard: View {
    let role: CameraRole
    @ObservedObject var model: CameraSetupViewModel

    var body: some View {
        let state = model.card(role)
        GroupBox {
            if state.loading {
                ProgressView("Loading camera settings…").frame(maxWidth: .infinity, minHeight: 240)
            } else if let draft = state.draft {
                VStack(alignment: .leading, spacing: 14) {
                    LabeledContent("Resolution", value: "\(draft.template.recording.width) × \(draft.template.recording.height)")
                    LabeledContent("Frame rate", value: "\(draft.template.recording.fps) fps")
                    LabeledContent("Sensor mode", value: formattedSensorMode(draft.template.recording.sensorMode))
                    LabeledContent("Denoise", value: draft.template.recording.denoise)
                    LabeledContent("Autofocus", value: draft.template.recording.autofocusMode)
                    TextField("Bitrate (Mbps)", text: binding(role, \.bitrateMbps, fallback: draft.bitrateMbps)).keyboardType(.decimalPad)
                        .textFieldStyle(.roundedBorder)
                    Picker("Exposure", selection: binding(role, \.exposureMode, fallback: draft.exposureMode)) {
                        ForEach(ExposureMode.allCases) { Text($0.rawValue).tag($0) }
                    }.pickerStyle(.segmented)
                    if draft.exposureMode == .manual {
                        TextField("Manual shutter (µs)", text: binding(role, \.manualShutterUs, fallback: draft.manualShutterUs)).keyboardType(.numberPad)
                            .textFieldStyle(.roundedBorder)
                        if let value = Int64(draft.manualShutterUs), value > 0 {
                            Text(formattedShutter(value)).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    Button("Restore recommended settings") { model.restoreRecommended(role) }
                    if state.busy { Label("Camera is recording or processing", systemImage: "clock").foregroundStyle(.orange) }
                    if let error = state.error { Text(error).foregroundStyle(.red).font(.footnote) }
                    if let confirmation = state.confirmation { Text(confirmation).foregroundStyle(GolfCamStyle.green) }
                    Button(state.saving ? "Saving…" : state.dirty ? "Save Changes" : "No Changes") { model.save(role) }
                        .buttonStyle(.borderedProminent).tint(GolfCamStyle.green)
                        .disabled(!state.canSave)
                }
            } else {
                ContentUnavailableView("Settings unavailable", systemImage: "video.slash", description: Text(state.error ?? "Could not connect to this camera."))
                    .frame(minHeight: 240)
                Button("Try again") { model.refresh(role) }
            }
        } label: {
            HStack { Text(role.title.uppercased()).font(.headline); Spacer(); Button { model.refresh(role) } label: { Image(systemName: "arrow.clockwise") }.disabled(state.loading || state.saving) }
        }
    }

    private func binding<Value>(_ role: CameraRole, _ keyPath: WritableKeyPath<CameraConfigDraft, Value>, fallback: Value) -> Binding<Value> {
        Binding(
            get: { model.card(role).draft?[keyPath: keyPath] ?? fallback },
            set: { value in model.edit(role) { $0[keyPath: keyPath] = value } }
        )
    }
}
