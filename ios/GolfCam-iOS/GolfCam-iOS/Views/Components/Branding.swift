import SwiftUI

enum GolfCamStyle {
    static let green = Color(red: 0.18, green: 0.78, blue: 0.42)
    static let panel = Color.white.opacity(0.07)
}

struct GolfCamHeader: View {
    let title: String
    var leading: (() -> Void)?
    var trailing: AnyView?

    var body: some View {
        HStack(spacing: 14) {
            if let leading {
                Button(action: leading) { Image(systemName: "chevron.left").font(.title3.bold()) }
                    .accessibilityLabel("Back")
            }
            Image(systemName: "figure.golf").foregroundStyle(GolfCamStyle.green)
            Text(title).font(.title2.bold())
            Spacer()
            trailing
        }
        .padding()
        .background(.ultraThinMaterial)
    }
}

struct CameraStatusCard: View {
    let camera: CameraUnit

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: camera.ready ? "video.fill" : "video.slash.fill")
                .font(.title2)
                .foregroundStyle(camera.ready ? GolfCamStyle.green : .orange)
                .frame(width: 42, height: 42)
                .background(.white.opacity(0.08), in: .circle)
            VStack(alignment: .leading, spacing: 4) {
                Text(camera.role.title).font(.headline)
                Text(camera.hostname).font(.caption).foregroundStyle(.secondary)
                if camera.healthy {
                    Text(camera.baseURL.absoluteString).font(.caption2).foregroundStyle(.secondary)
                } else {
                    Text("No verified address").font(.caption2).foregroundStyle(.secondary)
                }
            }
            Spacer()
            VStack(alignment: .trailing, spacing: 4) {
                Text(camera.ready ? "Ready" : camera.state.capitalized).font(.subheadline.bold())
                    .foregroundStyle(camera.ready ? GolfCamStyle.green : .orange)
                if let error = camera.error { Text(error).font(.caption2).foregroundStyle(.red).lineLimit(2) }
            }
        }
        .padding()
        .background(GolfCamStyle.panel, in: .rect(cornerRadius: 16))
    }
}

struct PrimaryActionButton: View {
    let title: String
    let systemImage: String
    var enabled = true
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Label(title, systemImage: systemImage)
                .font(.headline)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
        }
        .buttonStyle(.borderedProminent)
        .tint(GolfCamStyle.green)
        .foregroundStyle(.black)
        .disabled(!enabled)
    }
}
