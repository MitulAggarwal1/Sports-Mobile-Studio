import SwiftUI

struct VideoBankView: View {
    @Environment(\.dismiss) private var dismiss
    let captures: [LocalCapture]
    let onRefresh: () -> Void
    let onOpen: (LocalCapture) -> Void

    var body: some View {
        NavigationStack {
            Group {
                if captures.isEmpty {
                    ContentUnavailableView(
                        "No saved captures",
                        systemImage: "rectangle.stack.badge.play",
                        description: Text("Completed REST recordings are stored here on this iPhone.")
                    )
                } else {
                    List(captures) { capture in
                        Button {
                            onOpen(capture)
                            dismiss()
                        } label: {
                            HStack(spacing: 14) {
                                Image(systemName: "play.rectangle.fill").font(.title).foregroundStyle(GolfCamStyle.green)
                                VStack(alignment: .leading, spacing: 5) {
                                    Text(capture.capturedAt.formatted(date: .abbreviated, time: .shortened)).font(.headline)
                                    Text("Raw recording • Face + DTL • \(ByteCountFormatter.string(fromByteCount: capture.totalBytes, countStyle: .file))")
                                        .font(.caption).foregroundStyle(.secondary)
                                    if let saved = capture.savedSwing {
                                        Text("Detected swing · \(saved.duration, specifier: "%.2f") s").font(.caption)
                                    }
                                    Text(capture.id).font(.caption2).foregroundStyle(.tertiary).lineLimit(1)
                                }
                                Spacer()
                                Image(systemName: "chevron.right").foregroundStyle(.secondary)
                            }.padding(.vertical, 5)
                        }.buttonStyle(.plain)
                    }.refreshable { onRefresh() }
                }
            }
            .navigationTitle("Video Bank")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
                ToolbarItem(placement: .primaryAction) { Button(action: onRefresh) { Image(systemName: "arrow.clockwise") } }
            }
        }
        .preferredColorScheme(.dark)
    }
}
