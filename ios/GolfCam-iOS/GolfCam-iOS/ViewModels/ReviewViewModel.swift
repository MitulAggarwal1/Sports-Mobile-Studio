import AVFoundation
import Combine
import Foundation

@MainActor
final class ReviewViewModel: ObservableObject {
    let session: GolfSession
    let facePlayer: AVPlayer
    let dtlPlayer: AVPlayer
    let fps: Double

    @Published var positions: [CameraRole: Double] = [.face: 0, .dtl: 0]
    @Published var durations: [CameraRole: Double] = [.face: 0, .dtl: 0]
    @Published var impactMarkers: [CameraRole: Double] = [:]
    @Published var zoom: [CameraRole: CGFloat] = [.face: 1, .dtl: 1]
    @Published var pan: [CameraRole: CGSize] = [.face: .zero, .dtl: .zero]
    @Published var linked = true
    @Published var isPlaying = false
    @Published var playbackRate: Float = 1
    @Published var maximised: CameraRole?

    private var observers: [(AVPlayer, Any)] = []

    init(session: GolfSession) {
        self.session = session
        facePlayer = AVPlayer(url: session.faceVideoURL)
        dtlPlayer = AVPlayer(url: session.dtlVideoURL)
        fps = Double(max(1, session.fps))
        observe(facePlayer, role: .face)
        observe(dtlPlayer, role: .dtl)
    }

    deinit {
        for (player, token) in observers { player.removeTimeObserver(token) }
    }

    func player(for role: CameraRole) -> AVPlayer { role == .face ? facePlayer : dtlPlayer }

    func togglePlayback() {
        if isPlaying { pause() }
        else {
            facePlayer.playImmediately(atRate: playbackRate)
            dtlPlayer.playImmediately(atRate: playbackRate)
            isPlaying = true
        }
    }

    func pause() {
        facePlayer.pause(); dtlPlayer.pause(); isPlaying = false
    }

    func restart() {
        pause()
        seekBoth(face: 0, dtl: 0)
    }

    func setRate(_ value: Float) {
        playbackRate = value
        if isPlaying {
            facePlayer.rate = value
            dtlPlayer.rate = value
        }
    }

    func seek(role: CameraRole, seconds: Double) {
        pause()
        let value = max(0, min(seconds, durations[role] ?? seconds))
        seek(player(for: role), to: value)
        positions[role] = value
        guard linked else { return }
        let other: CameraRole = role == .face ? .dtl : .face
        let mapped = linkedTime(from: role, time: value)
        seek(player(for: other), to: mapped)
        positions[other] = mapped
    }

    func step(_ direction: Int) {
        pause()
        let delta = Double(direction) / fps
        if linked {
            seek(role: .face, seconds: (positions[.face] ?? 0) + delta)
        } else {
            for role in CameraRole.allCases { seek(role: role, seconds: (positions[role] ?? 0) + delta) }
        }
    }

    func markImpact(_ role: CameraRole) { impactMarkers[role] = positions[role] ?? 0 }

    func synchronize() {
        guard let face = impactMarkers[.face], let dtl = impactMarkers[.dtl] else { return }
        linked = true
        let targetDTL = max(0, (positions[.face] ?? face) - face + dtl)
        seek(player(for: .dtl), to: targetDTL)
        positions[.dtl] = targetDTL
    }

    func adjustZoom(_ role: CameraRole, value: CGFloat) { zoom[role] = min(4, max(1, value)) }
    func adjustPan(_ role: CameraRole, value: CGSize) { pan[role] = value }

    func resetViewport() {
        for role in CameraRole.allCases { zoom[role] = 1; pan[role] = .zero }
    }

    private func linkedTime(from role: CameraRole, time: Double) -> Double {
        guard let face = impactMarkers[.face], let dtl = impactMarkers[.dtl] else { return time }
        return role == .face ? max(0, time - face + dtl) : max(0, time - dtl + face)
    }

    private func seekBoth(face: Double, dtl: Double) {
        seek(facePlayer, to: face); seek(dtlPlayer, to: dtl)
        positions[.face] = face; positions[.dtl] = dtl
    }

    private func seek(_ player: AVPlayer, to seconds: Double) {
        player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
    }

    private func observe(_ player: AVPlayer, role: CameraRole) {
        let token = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 1 / 30, preferredTimescale: 600), queue: .main) { [weak self] time in
            guard let self else { return }
            // AVPlayer delivers this observer on the main queue.
            MainActor.assumeIsolated {
                let player = self.player(for: role)
                let current = time.seconds
                if current.isFinite { self.positions[role] = current }
                let duration = player.currentItem?.duration.seconds ?? 0
                if duration.isFinite && duration > 0 { self.durations[role] = duration }
                if player.timeControlStatus == .paused && self.facePlayer.timeControlStatus == .paused && self.dtlPlayer.timeControlStatus == .paused {
                    self.isPlaying = false
                }
            }
        }
        observers.append((player, token))
    }
}
