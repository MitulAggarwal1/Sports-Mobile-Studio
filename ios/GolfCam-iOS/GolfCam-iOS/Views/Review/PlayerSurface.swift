import AVKit
import SwiftUI

struct PlayerControllerView: UIViewControllerRepresentable {
    let player: AVPlayer

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let controller = AVPlayerViewController()
        controller.player = player
        controller.showsPlaybackControls = false
        controller.videoGravity = .resizeAspect
        return controller
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {
        if controller.player !== player { controller.player = player }
    }
}

struct UprightPlayerSurface: View {
    let player: AVPlayer
    let zoom: CGFloat
    let onZoom: (CGFloat) -> Void
    let pan: CGSize
    let onPan: (CGSize) -> Void
    let navigationEnabled: Bool
    @GestureState private var gestureScale: CGFloat = 1
    @GestureState private var gesturePan: CGSize = .zero

    var body: some View {
        GeometryReader { geometry in
            PlayerControllerView(player: player)
                .frame(width: geometry.size.height, height: geometry.size.width)
                .rotationEffect(.degrees(90))
                .scaleEffect(zoom * gestureScale)
                .position(x: geometry.size.width / 2 + pan.width + gesturePan.width, y: geometry.size.height / 2 + pan.height + gesturePan.height)
                .simultaneousGesture(
                    MagnifyGesture()
                        .updating($gestureScale) { value, state, _ in state = value.magnification }
                        .onEnded { value in onZoom(zoom * value.magnification) }
                )
                .simultaneousGesture(
                    DragGesture()
                        .updating($gesturePan) { value, state, _ in if navigationEnabled { state = value.translation } }
                        .onEnded { value in if navigationEnabled { onPan(CGSize(width: pan.width + value.translation.width, height: pan.height + value.translation.height)) } }
                )
        }
        .clipped()
        .background(Color.black)
        .accessibilityLabel("Rotated upright video")
    }
}
