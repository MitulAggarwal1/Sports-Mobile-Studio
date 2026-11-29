import XCTest
@testable import GolfCam_iOS

final class PreviewConnectionTests: XCTestCase {
    @MainActor
    func testBufferedStreamBecomesLiveOnlyWithFramesAndRetriesStalls() async {
        let connection = PreviewConnection()
        var statuses: [PreviewStatus] = []
        var sessions: [TestPlayback] = []
        let task = connection.connect(make: { _ in
            let session = TestPlayback(samples: [
                PreviewSample(displayedFrames: 0, buffering: true, failed: false),
                PreviewSample(displayedFrames: 1, buffering: false, failed: false)
            ])
            sessions.append(session)
            return session
        }, report: { status, _ in
            if statuses.last != status { statuses.append(status) }
        }, wait: { _ in await Task.yield() })
        await task.value
        XCTAssertEqual(Array(statuses.prefix(5)), [.connecting, .buffering, .live, .buffering, .reconnecting])
        XCTAssertEqual(statuses.last, .unavailable)
        XCTAssertEqual(sessions.map(\.starts), [1, 1, 1])
        XCTAssertEqual(sessions.map(\.stops), [1, 1, 1])
    }

    @MainActor
    func testLeavingWhileWaitingForFirstFrameStopsPlayerAndCancelsRetries() async {
        let connection = PreviewConnection()
        let session = TestPlayback(samples: [])
        var statuses: [PreviewStatus] = []
        var task: Task<Void, Never>!
        await withCheckedContinuation { (started: CheckedContinuation<Void, Never>) in
            task = connection.connect(make: { _ in session }, report: { state, _ in
                statuses.append(state)
                if state == .connecting { started.resume() }
            }, wait: { _ in try await Task.sleep(for: .seconds(30)) })
        }
        connection.stop()
        await task.value
        XCTAssertEqual(session.stops, 1)
        XCTAssertEqual(statuses, [.connecting])
    }

    @MainActor
    func testFailedStreamReleasesEachAttemptWithoutReportingLive() async {
        let connection = PreviewConnection()
        var sessions: [TestPlayback] = []
        var statuses: [PreviewStatus] = []
        await connection.connect(make: { _ in
            let session = TestPlayback(samples: [PreviewSample(displayedFrames: 0, buffering: false, failed: true)])
            sessions.append(session)
            return session
        }, report: { state, _ in statuses.append(state) }, wait: { _ in }).value
        XCTAssertEqual(statuses, [.connecting, .reconnecting, .connecting, .reconnecting, .connecting, .unavailable])
        XCTAssertEqual(sessions.map(\.stops), [1, 1, 1])
    }

    @MainActor
    func testIndependentConcurrentStreamsRetryAndRelease() async {
        let healthy = PreviewConnection(), failing = PreviewConnection()
        let running = TestPlayback(samples: [])
        running.advance = true
        var healthyLive = false
        let healthyTask = healthy.connect(make: { _ in running }, report: { state, _ in
            if state == .live { healthyLive = true }
        }, wait: { _ in await Task.yield() })
        var requestedSoftware: [Bool] = []
        let broken = TestPlayback(samples: [PreviewSample(displayedFrames: 0, buffering: false, failed: true,
                                                           bytes: 1024, decoded: 10, state: "error")])
        await failing.connect(make: { software in
            requestedSoftware.append(software)
            return broken
        }, report: { state, message in
            XCTAssertNotEqual(state, .live)
            if state == .unavailable { XCTAssertTrue(message.contains("waiting for display")) }
        }, wait: { _ in await Task.yield() }).value
        XCTAssertTrue(healthyLive)
        XCTAssertEqual(requestedSoftware, [false, true, true])
        XCTAssertEqual(broken.stops, 3)
        let replacement = TestPlayback(samples: [])
        replacement.advance = true
        var retryTask: Task<Void, Never>!
        await withCheckedContinuation { (live: CheckedContinuation<Void, Never>) in
            var reported = false
            retryTask = failing.connect(make: { _ in replacement }, report: { status, _ in
                if status == .live && !reported { reported = true; live.resume() }
            }, wait: { _ in await Task.yield() })
        }
        failing.stop()
        await retryTask.value
        XCTAssertEqual(replacement.stops, 1)
        XCTAssertEqual(running.starts, 1)
        XCTAssertEqual(running.stops, 0)
        healthy.stop()
        await healthyTask.value
        XCTAssertEqual(running.stops, 1)
    }

    func testAlignmentGuidesFitRotatedVideo() {
        let panel = CGSize(width: 150, height: 300)
        let video = CGSize(width: 640, height: 360)
        for rotation in [0, 180] {
            XCTAssertEqual(PreviewGeometry.fitted(video: video, rotation: rotation, inside: panel),
                           CGSize(width: 150, height: 84.375))
        }
        for rotation in [90, 270] {
            let fitted = PreviewGeometry.fitted(video: video, rotation: rotation, inside: panel)
            XCTAssertEqual(fitted.width, 150)
            XCTAssertEqual(fitted.height, 150 * 16 / 9, accuracy: 0.001)
        }
        XCTAssertEqual(PreviewGeometry.fitted(video: CGSize(width: 360, height: 640), rotation: 0, inside: panel),
                       PreviewGeometry.fitted(video: video, rotation: 90, inside: panel))
        XCTAssertEqual(PreviewGeometry.fitted(video: .zero, rotation: 90, inside: panel), .zero)
    }
}

@MainActor
private final class TestPlayback: PreviewPlayback {
    var samples: [PreviewSample]
    var starts = 0
    var stops = 0
    var advance = false
    private var frame = 0
    init(samples: [PreviewSample]) { self.samples = samples }
    func start() { starts += 1 }
    func stop() { stops += 1 }
    func sample() -> PreviewSample {
        if advance { frame += 1; return PreviewSample(displayedFrames: frame, buffering: false, failed: false) }
        if samples.count > 1 { return samples.removeFirst() }
        return samples.first ?? PreviewSample(displayedFrames: 0, buffering: false, failed: false)
    }
}
