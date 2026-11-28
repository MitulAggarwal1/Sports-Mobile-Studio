import SwiftUI

struct RecordingView: View {
    let cameras: [CameraUnit]
    let stage: CaptureStage
    let secondsRemaining: Int?
    let detail: String
    var onStop: (() -> Void)? = nil

    var body: some View {
        VStack(spacing: 0) {
            GolfCamHeader(title: "GolfCam")
            ScrollView {
                VStack(spacing: 20) {
                    ZStack {
                        Circle().stroke(.white.opacity(0.12), lineWidth: 12)
                        Circle().trim(from: 0, to: stage == .recording ? 0.78 : 0.28)
                            .stroke(stage == .recording ? Color.red : GolfCamStyle.green, style: StrokeStyle(lineWidth: 12, lineCap: .round))
                            .rotationEffect(.degrees(-90))
                        if let secondsRemaining {
                            Text("\(secondsRemaining)").font(.system(size: 60, weight: .bold, design: .rounded)).contentTransition(.numericText())
                        } else {
                            ProgressView().controlSize(.large)
                        }
                    }
                    .frame(width: 180, height: 180)
                    Text(stage.rawValue.capitalized).font(.largeTitle.bold())
                    Text(detail).foregroundStyle(.secondary)
                    if stage == .recording, let onStop {
                        Button(action: onStop) {
                            Label("Stop recording", systemImage: "stop.circle.fill")
                                .frame(maxWidth: 360).padding(.vertical, 14)
                        }
                        .buttonStyle(.borderedProminent).tint(.red)
                    }
                    HStack {
                        ForEach(cameras) { camera in
                            Label(camera.role.shortTitle, systemImage: "video.fill")
                                .foregroundStyle(GolfCamStyle.green).frame(maxWidth: .infinity)
                        }
                    }
                    .padding().background(GolfCamStyle.panel, in: .rect(cornerRadius: 16)).padding(.horizontal)
                }.padding(.vertical)
            }
        }
    }
}
