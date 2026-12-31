import SwiftUI

struct AddGolfCamView: View {
    @StateObject var viewModel: AddGolfCamViewModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section("GolfCam system") {
                    ForEach(viewModel.membership.members) { member in
                        HStack {
                            VStack(alignment: .leading) {
                                Text(member.role?.title ?? "Unassigned camera").fontWeight(.semibold)
                                Text(member.deviceId).font(.caption).foregroundStyle(.secondary)
                                Text(member.baseURL.absoluteString).font(.caption2).foregroundStyle(.secondary)
                            }
                            Spacer()
                            Button { viewModel.changeWiFi(for: member) } label: { Image(systemName: "wifi") }.accessibilityLabel("Change Wi-Fi")
                            Button(role: .destructive) { viewModel.remove(deviceID: member.deviceId) } label: { Image(systemName: "trash") }
                        }
                    }
                    if !viewModel.membership.members.isEmpty {
                        Button("Reset GolfCam onboarding", role: .destructive) { viewModel.resetSystem() }
                    }
                }
                content
                if !viewModel.message.isEmpty { Section { Text(viewModel.message).font(.footnote).foregroundStyle(.secondary) } }
            }
            .navigationTitle("Add GolfCam System")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
        }
        .preferredColorScheme(.dark)
    }

    @ViewBuilder private var content: some View {
        switch viewModel.step {
        case .enterSetupNetwork:
            Section("Connect a camera") {
                TextField("GolfCam-Setup-XXXX", text: $viewModel.setupSSID).textInputAutocapitalization(.characters).autocorrectionDisabled()
                Text("iOS does not allow apps to scan nearby Wi-Fi names. Enter the setup network printed on the camera, then approve the iOS join prompt.")
                    .font(.footnote).foregroundStyle(.secondary)
                SecureField("Camera setup passphrase", text: $viewModel.setupPassphrase)
                Button("Join and find Wi-Fi networks") { viewModel.connectToSetupNetwork() }
            }
        case .connecting, .transitioning, .verifying:
            Section { HStack { ProgressView(); Text(progressTitle) } }
        case .chooseWiFi:
            Section("Choose home Wi-Fi") {
                Text("This is the camera's cached pre-setup scan and may be incomplete.").font(.footnote).foregroundStyle(.secondary)
                ForEach(viewModel.networks) { network in
                    Button { viewModel.choose(network) } label: {
                        HStack { Text(network.ssid); Spacer(); Image(systemName: network.isOpen ? "wifi" : "lock.fill"); Text("\(network.signal)") }
                    }
                }
                Button("Enter network manually") { viewModel.useManualSSID() }
            }
        case .enterPassword:
            Section("Home Wi-Fi details") {
                TextField("Network name", text: $viewModel.manualSSID).textInputAutocapitalization(.never).autocorrectionDisabled()
                SecureField("Password (leave blank for open Wi-Fi)", text: $viewModel.homePassword)
                Text("The password is sent directly to this camera and is never saved by the app.").font(.footnote).foregroundStyle(.secondary)
                Button("Send Wi-Fi details") { viewModel.submitWiFi() }.disabled(viewModel.manualSSID.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        case .assignRoles:
            Section("Assign camera views") {
                Picker("Face-On camera", selection: $viewModel.faceDeviceID) {
                    ForEach(viewModel.membership.members) { Text($0.deviceId).tag($0.deviceId) }
                }
                Text("The other camera will be Down-the-Line.").font(.footnote).foregroundStyle(.secondary)
                Button("Save and verify roles") { viewModel.saveRoles() }
            }
        case .complete:
            Section { Label("Both cameras are configured and verified.", systemImage: "checkmark.circle.fill").foregroundStyle(.green) }
        case .failed(let message):
            Section("Setup needs attention") {
                Text(message).foregroundStyle(.red)
                Button("Retry") { viewModel.retry() }
            }
        }
    }

    private var progressTitle: String {
        switch viewModel.step {
        case .connecting: "Connecting to camera…"
        case .transitioning: "Finding camera on home Wi-Fi…"
        case .verifying: "Saving and verifying roles…"
        default: "Working…"
        }
    }
}
