import SwiftUI

struct CaptureView: View {
    let cameras: [CameraUnit]
    let scanning: Bool
    let status: String
    let onScan: () -> Void
    let onRecord: () -> Void
    let onBank: () -> Void
    let onSettings: () -> Void
    let onAlign: () -> Void
    let onAddGolfCam: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            GolfCamHeader(
                title: "GolfCam",
                trailing: AnyView(HStack {
                    Button(action: onBank) { Image(systemName: "rectangle.stack.fill") }.accessibilityLabel("Video bank")
                    Button(action: onSettings) { Image(systemName: "gearshape.fill") }.accessibilityLabel("Settings")
                })
            )
            ScrollView {
                VStack(spacing: 16) {
                    HStack {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("Camera setup").font(.title.bold())
                            Text("Connect both views before recording your swing.").foregroundStyle(.secondary)
                        }
                        Spacer()
                    }
                    ForEach(cameras) { CameraStatusCard(camera: $0) }
                    if scanning {
                        ProgressView().controlSize(.large).padding(.top, 24)
                    } else if cameras.isEmpty {
                        ContentUnavailableView("No cameras", systemImage: "wifi.slash", description: Text("Scan or check the configured URLs."))
                    }
                    Text(status).font(.footnote).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
                    Button(action: onScan) {
                        Label(scanning ? "Scanning…" : "Scan", systemImage: "arrow.clockwise")
                            .frame(maxWidth: .infinity).padding(.vertical, 8)
                    }
                    .buttonStyle(.bordered)
                    .disabled(scanning)
                    Button(action: onAddGolfCam) {
                        Label("Add GolfCam System", systemImage: "plus.circle").frame(maxWidth: .infinity).padding(.vertical, 8)
                    }.buttonStyle(.bordered)
                    VStack(spacing: 8) {
                        Button(action: onAlign) { Label("Align cameras", systemImage: "viewfinder").frame(maxWidth: .infinity).padding(.vertical, 14) }
                            .buttonStyle(.bordered).disabled(scanning)
                        PrimaryActionButton(
                            title: "Record swing",
                            systemImage: "record.circle",
                            enabled: !scanning && cameras.count == 2 && cameras.allSatisfy(\.ready),
                            action: onRecord
                        )
                    }
                }
                .padding()
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
        }
    }
}
