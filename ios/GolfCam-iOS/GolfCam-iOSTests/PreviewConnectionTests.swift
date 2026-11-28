import XCTest
@testable import GolfCam_iOS

final class PreviewConnectionTests: XCTestCase {
    @MainActor
    func testBufferedStreamBecomesLiveOnlyWithFramesAndRetriesStalls() async {
        let connection = PreviewConnection()
        var statuses: [PreviewStatus] = []
        var sessions: [TestPlayback] = []
        let task = connection.connect(make: {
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
            task = connection.connect(make: { session }, report: { state, _ in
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
        await connection.connect(make: {
            let session = TestPlayback(samples: [PreviewSample(displayedFrames: 0, buffering: false, failed: true)])
            sessions.append(session)
            return session
        }, report: { state, _ in statuses.append(state) }, wait: { _ in }).value
        XCTAssertEqual(statuses, [.connecting, .reconnecting, .connecting, .reconnecting, .connecting, .unavailable])
        XCTAssertEqual(sessions.map(\.stops), [1, 1, 1])
    }
}

@MainActor
private final class TestPlayback: PreviewPlayback {
    var samples: [PreviewSample]
    var starts = 0
    var stops = 0
    init(samples: [PreviewSample]) { self.samples = samples }
    func start() { starts += 1 }
    func stop() { stops += 1 }
    func sample() -> PreviewSample {
        if samples.count > 1 { return samples.removeFirst() }
        return samples.first ?? PreviewSample(displayedFrames: 0, buffering: false, failed: false)
    }
}
