import AVFoundation
import Combine
import Foundation

@MainActor
final class ReviewViewModel: ObservableObject {
    let session: GolfSession
    let facePlayer: AVPlayer
    let dtlPlayer: AVPlayer
    private let loop: ClosedRange<Double>?
    private let defaults: UserDefaults

    @Published var positions: [CameraRole: Double] = [.face: 0, .dtl: 0]
    @Published var durations: [CameraRole: Double] = [.face: 0, .dtl: 0]
    @Published var impactMarkers: [CameraRole: Double] = [:]
    @Published var zoom: [CameraRole: CGFloat] = [.face: 1, .dtl: 1]
    @Published var pan: [CameraRole: CGSize] = [.face: .zero, .dtl: .zero]
    @Published var linked = true {
        didSet {
            guard oldValue != linked else { return }
            pause()
            if linked { seek(role: .face, seconds: positions[.face] ?? 0) }
        }
    }
    @Published var isPlaying = false
    @Published var playbackRate: Float = 1
    @Published var maximised: CameraRole?
    @Published private(set) var rates: [CameraRole: Double] = [:]
    @Published private(set) var correction: Double?
    @Published private(set) var playbackError: String?
    private var frames: [CameraRole: [Double]] = [:]
    private var observers: [(AVPlayer, Any)] = []
    private var startTask: Task<Void, Never>?
    private var lastScheduled = 0.0

    init(session: GolfSession, loop: ClosedRange<Double>? = nil, defaults: UserDefaults = .standard) {
        self.session = session
        self.loop = loop
        self.defaults = defaults
        facePlayer = AVPlayer(url: session.faceVideoURL)
        dtlPlayer = AVPlayer(url: session.dtlVideoURL)
        if let key = session.correctionKey { correction = defaults.object(forKey: key) as? Double }
        for role in CameraRole.allCases {
            let p = player(for: role)
            p.automaticallyWaitsToMinimizeStalling = false
            observe(p, role: role)
        }
    }

    deinit {
        startTask?.cancel()
        for (player, token) in observers { player.removeTimeObserver(token) }
    }

    func player(for role: CameraRole) -> AVPlayer { role == .face ? facePlayer : dtlPlayer }

    private func timeline(offset: Double) -> ReviewTimeline? {
        ReviewTimeline(offset: offset, faceDuration: durations[.face] ?? 0, dtlDuration: durations[.dtl] ?? 0)
    }

    private var automaticOffset: Double? {
        session.mediaOffset.flatMap { timeline(offset: $0)?.offset }
    }

    var timeline: ReviewTimeline? {
        timeline(offset: (automaticOffset ?? 0) + (correction ?? 0)) ?? timeline(offset: 0)
    }

    var timingDescription: String {
        if !linked { return "Independent playback" }
        if let correction {
            return timeline(offset: (automaticOffset ?? 0) + correction) == nil
                ? "Saved impact correction lies outside this pair. Using media zero."
                : "Manual impact correction"
        }
        guard automaticOffset != nil else { return "Timing unavailable or incompatible. Linked positions use media zero." }
        if session.faceVideoURL == session.dtlVideoURL { return "Both views use the same video." }
        if session.captureTiming?.conflictsWithPhone == true { return "Phone estimate of encoder startup. Camera clocks disagree." }
        return "Estimated from encoder starts. Clock agreement and first-frame alignment are unverified."
    }

    var timingLabel: String {
        if !linked { return "Independent" }
        if correction != nil { return "Manual sync" }
        if session.faceVideoURL == session.dtlVideoURL { return "Demo" }
        return automaticOffset == nil ? "Sync unverified" : "Sync estimated"
    }

    func prepare() async {
        for role in CameraRole.allCases {
            guard let asset = player(for: role).currentItem?.asset else { continue }
            if let value = try? await asset.load(.duration).seconds, value.isFinite, value > 0 { durations[role] = value }
            if let track = try? await asset.loadTracks(withMediaType: .video).first,
               let fps = try? await track.load(.nominalFrameRate), fps.isFinite, fps > 0 { rates[role] = Double(fps) }
        }
        guard !Task.isCancelled else { return }
        if linked && !isPlaying { seek(role: .face, seconds: loop?.lowerBound ?? positions[.face] ?? 0) }
        guard loop == nil else { return }
        for role in CameraRole.allCases {
            let url = role == .face ? session.faceVideoURL : session.dtlVideoURL
            if !Task.isCancelled && url.isFileURL {
                frames[role] = try? await presentationTimes(in: AVURLAsset(url: url))
            }
        }
    }

    func togglePlayback() {
        if isPlaying { pause(); return }
        guard timeline != nil || !linked else { return }
        var face = positions[.face] ?? 0
        var dtl = positions[.dtl] ?? 0
        if linked, let timeline {
            let beginning = max(loop?.lowerBound ?? 0, timeline.faceRange.lowerBound)
            let end = min(loop?.upperBound ?? .infinity, timeline.faceRange.upperBound)
            guard end > beginning else {
                playbackError = "This swing window falls outside the common playback interval."
                return
            }
            if face < beginning || face >= end - 0.001 { face = beginning }
            (face, dtl) = timeline.pair(from: .face, seconds: face)
        }
        start(face: face, dtl: dtl)
    }

    private func start(face: Double, dtl: Double) {
        pause()
        isPlaying = true
        playbackError = nil
        startTask = Task { [weak self] in
            guard let self else { return }
            // setRate(atHostTime:) requires ready items. Both exact seeks must also finish.
            let deadline = ProcessInfo.processInfo.systemUptime + 10
            while facePlayer.status != .readyToPlay || dtlPlayer.status != .readyToPlay {
                if Task.isCancelled { return }
                if facePlayer.status == .failed || dtlPlayer.status == .failed || ProcessInfo.processInfo.systemUptime >= deadline {
                    playbackError = "One or both videos could not start."
                    pause()
                    return
                }
                do { try await Task.sleep(for: .milliseconds(30)) } catch { return }
            }
            let f = mediaTime(face), d = mediaTime(dtl)
            async let faceReady = facePlayer.seek(to: f, toleranceBefore: .zero, toleranceAfter: .zero)
            async let dtlReady = dtlPlayer.seek(to: d, toleranceBefore: .zero, toleranceAfter: .zero)
            let ready = await (faceReady, dtlReady)
            guard !Task.isCancelled else { return }
            guard ready.0 && ready.1 else { pause(); return }
            let host = CMClockGetTime(CMClockGetHostTimeClock()) + mediaTime(0.1)
            facePlayer.setRate(playbackRate, time: f, atHostTime: host)
            dtlPlayer.setRate(playbackRate, time: d, atHostTime: host)
            lastScheduled = ProcessInfo.processInfo.systemUptime
            startTask = nil
        }
    }

    func pause() {
        if isPlaying && startTask == nil {
            for role in CameraRole.allCases {
                let position = player(for: role).currentTime().seconds
                if position.isFinite { positions[role] = position }
            }
        }
        if let startTask {
            startTask.cancel()
            facePlayer.currentItem?.cancelPendingSeeks()
            dtlPlayer.currentItem?.cancelPendingSeeks()
        }
        startTask = nil
        facePlayer.pause()
        dtlPlayer.pause()
        isPlaying = false
    }

    func restart() {
        if linked { seek(role: .face, seconds: loop?.lowerBound ?? 0) }
        else { pause(); move(.face, to: 0); move(.dtl, to: 0) }
    }

    func setRate(_ value: Float) {
        playbackRate = value
        if isPlaying { pause(); togglePlayback() }
    }

    func seek(role: CameraRole, seconds: Double) {
        pause()
        if linked, let timeline {
            let pair = timeline.pair(from: role, seconds: seconds)
            move(.face, to: pair.face)
            move(.dtl, to: pair.dtl)
        } else {
            move(role, to: max(0, min(seconds, durations[role] ?? 0)))
        }
    }

    func step(_ direction: Int) {
        pause()
        for role in linked ? [CameraRole.face] : CameraRole.allCases {
            let position = positions[role] ?? 0
            let fallback = position + Double(direction) / (rates[role] ?? Double(max(1, session.fps)))
            let next = direction > 0 ? frames[role]?.first { $0 > position + 0.000001 }
                                     : frames[role]?.last { $0 < position - 0.000001 }
            seek(role: role, seconds: next ?? fallback)
        }
    }

    func markImpact(_ role: CameraRole) { impactMarkers[role] = positions[role] ?? 0 }

    func synchronize() {
        guard let face = impactMarkers[.face], let dtl = impactMarkers[.dtl], timeline(offset: dtl - face) != nil else { return }
        correction = dtl - face - (automaticOffset ?? 0)
        if let key = session.correctionKey { defaults.set(correction, forKey: key) }
        linked = true
        seek(role: .face, seconds: face)
    }

    func resetCorrection() {
        correction = nil
        impactMarkers = [:]
        if let key = session.correctionKey { defaults.removeObject(forKey: key) }
        seek(role: .face, seconds: positions[.face] ?? 0)
    }

    func adjustZoom(_ role: CameraRole, value: CGFloat) { zoom[role] = min(4, max(1, value)) }
    func adjustPan(_ role: CameraRole, value: CGSize) { pan[role] = value }

    func resetViewport() {
        for role in CameraRole.allCases { zoom[role] = 1; pan[role] = .zero }
    }

    private func mediaTime(_ seconds: Double) -> CMTime { CMTime(seconds: seconds, preferredTimescale: 1_000_000) }

    private func move(_ role: CameraRole, to seconds: Double) {
        player(for: role).seek(to: mediaTime(seconds), toleranceBefore: .zero, toleranceAfter: .zero)
        positions[role] = seconds
    }

    private func observe(_ player: AVPlayer, role: CameraRole) {
        let token = player.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 60), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick(role) }
        }
        observers.append((player, token))
    }

    private func tick(_ role: CameraRole) {
        guard isPlaying, startTask == nil else { return }
        let face = facePlayer.currentTime().seconds, dtl = dtlPlayer.currentTime().seconds
        guard face.isFinite, dtl.isFinite else { return }
        positions[role] = role == .face ? face : dtl
        if linked, let timeline {
            let end = min(loop?.upperBound ?? .infinity, timeline.faceRange.upperBound)
            if face >= end - 0.001 || dtl >= end + timeline.offset - 0.001 {
                let p = timeline.pair(from: .face, seconds: loop?.lowerBound ?? end)
                if loop != nil { start(face: p.face, dtl: p.dtl) }
                else { seek(role: .face, seconds: p.face) }
                return
            }
            guard ProcessInfo.processInfo.systemUptime - lastScheduled > 0.4 else { return }
            let frameSeconds = 1 / (rates[.dtl] ?? Double(max(1, session.fps)))
            if timeline.needsCorrection(face: face, dtl: dtl, frameSeconds: frameSeconds) {
                let p = timeline.pair(from: .face, seconds: face)
                start(face: p.face, dtl: p.dtl)
                return
            }
        }
        if facePlayer.timeControlStatus == .paused && dtlPlayer.timeControlStatus == .paused &&
            ProcessInfo.processInfo.systemUptime - lastScheduled > 0.4 { pause() }
    }
}
