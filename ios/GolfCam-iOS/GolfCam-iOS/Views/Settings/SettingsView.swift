import SwiftUI

struct SettingsView: View {
    @State private var draft: GolfCamSettings
    @State private var showCameraSetup = false
    let testResults: [CameraRole: String]
    let onSave: (GolfCamSettings) -> Void
    let onTest: (CameraRole) -> Void
    let onRestore: () -> Void
    let onDone: () -> Void

    init(
        settings: GolfCamSettings,
        testResults: [CameraRole: String],
        onSave: @escaping (GolfCamSettings) -> Void,
        onTest: @escaping (CameraRole) -> Void,
        onRestore: @escaping () -> Void,
        onDone: @escaping () -> Void
    ) {
        _draft = State(initialValue: settings)
        self.testResults = testResults
        self.onSave = onSave
        self.onTest = onTest
        self.onRestore = onRestore
        self.onDone = onDone
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("Operating mode") {
                    Picker("Mode", selection: $draft.operatingMode) {
                        ForEach(OperatingMode.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                    }.pickerStyle(.segmented)
                    Text(draft.operatingMode == .demo ? "Uses demo video and does not contact the cameras." : "Uses both Raspberry Pi REST cameras.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                Section("Face-On camera") {
                    TextField("Base URL", text: $draft.faceURL).textInputAutocapitalization(.never).keyboardType(.URL)
                    rotationPicker(role: .face)
                    Button("Test REST Camera") { onSave(draft); onTest(.face) }
                    if let result = testResults[.face] { Text(result).font(.footnote).foregroundStyle(.secondary) }
                }
                Section("Down-the-Line camera") {
                    TextField("Base URL", text: $draft.dtlURL).textInputAutocapitalization(.never).keyboardType(.URL)
                    rotationPicker(role: .dtl)
                    Button("Test REST Camera") { onSave(draft); onTest(.dtl) }
                    if let result = testResults[.dtl] { Text(result).font(.footnote).foregroundStyle(.secondary) }
                }
                if draft.operatingMode == .rest {
                    Section("Camera setup") {
                        Button("Test both cameras") { onSave(draft); onTest(.face); onTest(.dtl) }
                        Button("Open Camera Setup") { onSave(draft); showCameraSetup = true }
                        Text("View and update bitrate and exposure independently on each REST camera.")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                }
                if draft.operatingMode == .demo {
                    Section("Demo recording") {
                        Stepper("Duration: \(draft.recordingDurationSeconds) seconds", value: $draft.recordingDurationSeconds, in: 3...30)
                    }
                }
                Section {
                    Button("Restore defaults", role: .destructive) {
                        onRestore()
                        draft = GolfCamSettings()
                    }
                }
            }
            .sheet(isPresented: $showCameraSetup) { CameraSetupView(settings: draft) }
            .navigationTitle("Settings")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel", action: onDone) }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { onSave(draft); onDone() }.fontWeight(.semibold)
                }
            }
        }
        .preferredColorScheme(.dark)
    }

    private func rotationPicker(role: CameraRole) -> some View {
        Picker("Preview rotation", selection: Binding(
            get: { draft.previewRotation(for: role) },
            set: { draft.setPreviewRotation($0, for: role) }
        )) {
            ForEach([0, 90, 180, 270], id: \.self) { Text("\($0)°").tag($0) }
        }
        .pickerStyle(.segmented)
    }
}
