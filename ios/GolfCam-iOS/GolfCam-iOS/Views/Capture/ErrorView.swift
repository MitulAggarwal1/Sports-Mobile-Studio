import SwiftUI

struct ErrorView: View {
    let message: String
    let retry: () -> Void

    var body: some View {
        VStack(spacing: 20) {
            Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 56)).foregroundStyle(.orange)
            Text("GolfCam couldn’t continue").font(.title.bold())
            Text(message).multilineTextAlignment(.center).foregroundStyle(.secondary).textSelection(.enabled)
            PrimaryActionButton(title: "Try again", systemImage: "arrow.clockwise", action: retry)
        }
        .padding(30).frame(maxWidth: 520)
    }
}
