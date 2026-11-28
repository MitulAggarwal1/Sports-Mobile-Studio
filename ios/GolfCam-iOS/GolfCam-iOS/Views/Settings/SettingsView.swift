import SwiftUI

struct SettingsView: View {
    @State private var draft: GolfCamSettings
    @State private var showCameraSetup = false
    let verified: CameraURLs
    let membership: GolfCamSystemMembership
    let testResults: [CameraRole: String]
    let swingLab: SwingDetectionLabController
    let onManageSystem: () -> Void
    let onSave: (GolfCamSettings) -> Void
    let onTest: (CameraRole) -> Void
    let onRestore: () -> Void
    let onDone: () -> Void

    init(
        settings: GolfCamSettings,
        membership: GolfCamSystemMembership,
        verified: CameraURLs,
        testResults: [CameraRole: String],
        swingLab: SwingDetectionLabController,
        onManageSystem: @escaping () -> Void,
        onSave: @escaping (GolfCamSettings) -> Void,
        onTest: @escaping (CameraRole) -> Void,
        onRestore: @escaping () -> Void,
        onDone: @escaping () -> Void
    ) {
        _draft = State(initialValue: settings)
        self.verified = verified
        self.membership = membership
        self.testResults = testResults
        self.swingLab = swingLab
        self.onManageSystem = onManageSystem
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
                Section("GolfCam system") {
                    if membership.members.isEmpty {
                        Text("No saved cameras").foregroundStyle(.secondary)
                    } else {
                        ForEach(membership.members) { member in
                            VStack(alignment: .leading) {
                                Text(member.role?.title ?? "Unassigned camera")
                                Text("\(member.deviceId) • Last saved: \(member.baseURL.absoluteString)").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                    Button(membership.members.isEmpty ? "Add GolfCam System" : "Manage saved cameras", action: onManageSystem)
                }
                Section("Face-On camera") {
                    addressNote(.face)
                    TextField("Saved fallback URL", text: $draft.faceURL).textInputAutocapitalization(.never).keyboardType(.URL)
                    rotationPicker(role: .face)
                    Button("Test saved URL") { onSave(draft); onTest(.face) }
                    if let result = testResults[.face] { Text(result).font(.footnote).foregroundStyle(.secondary) }
                }
                Section("Down-the-Line camera") {
                    addressNote(.dtl)
                    TextField("Saved fallback URL", text: $draft.dtlURL).textInputAutocapitalization(.never).keyboardType(.URL)
                    rotationPicker(role: .dtl)
                    Button("Test saved URL") { onSave(draft); onTest(.dtl) }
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
#if DEBUG
                Section("GolfCam Developer Tools") {
                    NavigationLink("Swing Detection Lab") { SwingDetectionLabView(controller: swingLab) }
                    Text("Analyze Face-On recordings, label candidates, record missed swings, and export verifier training metadata.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
#endif
                Section {
                    Button("Restore defaults", role: .destructive) {
                        onRestore()
                        draft = GolfCamSettings()
                    }
                }
            }
            .sheet(isPresented: $showCameraSetup) { CameraSetupView(settings: setupSettings) }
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

    private var setupSettings: GolfCamSettings {
        var current = draft
        if let face = verified.face { current.faceURL = face.absoluteString }
        if let dtl = verified.dtl { current.dtlURL = dtl.absoluteString }
        return current
    }

    private func addressNote(_ role: CameraRole) -> some View {
        VStack(alignment: .leading) {
            Text(verified[role].map { "Last verified by scan: " + $0.absoluteString } ?? "No address verified by this scan")
            Text("Saved fallback address").foregroundStyle(.secondary)
        }.font(.footnote)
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
