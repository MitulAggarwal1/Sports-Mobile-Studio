import XCTest
@testable import GolfCam_iOS

final class PreviewConnectionTests: XCTestCase {
    private func response(_ seq: Int, headers: String = "", body: String = "") -> Data {
        Data("RTSP/1.0 200 OK\r\nCSeq: \(seq)\r\n\(headers)Content-Length: \(body.utf8.count)\r\n\r\n\(body)".utf8)
    }

    private func packet(_ seq: Int, _ nal: [UInt8], marker: Bool = true, channel: UInt8 = 4) -> Data {
        let header: [UInt8] = [128, marker ? 224 : 96, UInt8(seq >> 8), UInt8(seq & 255), 0, 0, 0, 10, 1, 2, 3, 4]
        return Data([36, channel, 0, UInt8(header.count + nal.count)] + header + nal)
    }

    private func stream(sets: Bool = true) throws -> RTSPPreviewStream {
        let base = "rtsp://192.0.2.21:8554/preview"
        var stream = RTSPPreviewStream(url: URL(string: base)!)
        XCTAssertTrue(String(decoding: stream.describe(), as: UTF8.self).contains("DESCRIBE \(base) RTSP/1.0"))
        let sdp = "v=0\r\ns= \r\nm=video 0 RTP/AVP 96\r\na=control:trackID=0\r\na=rtpmap:96 H264/90000\r\n"
            + (sets ? "a=fmtp:96 packetization-mode=1; sprop-parameter-sets=ZwE=,aAI=\r\n" : "")
        let message = response(1, headers: "Content-Base: \(base)/\r\n", body: sdp)
        XCTAssertTrue(try stream.receive(message.dropLast(1)).isEmpty)
        guard case .send(let setup) = try stream.receive(message.suffix(1)).first else {
            throw RTSPPreviewError("Missing SETUP")
        }
        let wire = String(decoding: setup, as: UTF8.self)
        XCTAssertTrue(wire.contains("SETUP \(base)/trackID=0"))
        XCTAssertTrue(wire.contains("RTP/AVP/TCP;unicast;interleaved=0-1"))
        let headers = "Transport: RTP/AVP/TCP;unicast;interleaved=4-5\r\nSession: abc;timeout=55\r\n"
        guard case .send(let play) = try stream.receive(response(2, headers: headers)).first else {
            throw RTSPPreviewError("Missing PLAY")
        }
        XCTAssertTrue(String(decoding: play, as: UTF8.self).contains("Session: abc\r\n"))
        return stream
    }

    func testTCPFramingKeyframeGateFUWrapRTCPAndTeardown() throws {
        var reader = try stream()
        let data = response(3) + packet(1, [0], channel: 5) + packet(65534, [0x41, 1])
            + packet(65535, [0x7c, 0x85, 1, 2], marker: false) + packet(0, [0x7c, 0x45, 3])
        var frames: [PreviewPicture] = []
        for byte in data {
            for event in try reader.receive(Data([byte])) {
                if case .picture(let picture) = event { frames.append(picture) }
            }
        }
        XCTAssertEqual(reader.packets, 3)
        XCTAssertEqual(frames.count, 1)
        let frame = try XCTUnwrap(frames.first)
        XCTAssertEqual(frame.sps, Data([103, 1]))
        XCTAssertEqual(frame.pps, Data([104, 2]))
        XCTAssertEqual(frame.avcc, Data([0, 0, 0, 4, 0x65, 1, 2, 3]))
        XCTAssertTrue(frame.keyframe)
        XCTAssertNotNil(try reader.keepAlive())
        XCTAssertTrue(try reader.receive(response(4)).isEmpty)
        XCTAssertTrue(String(decoding: try XCTUnwrap(reader.teardown()), as: UTF8.self).hasPrefix("TEARDOWN "))
        XCTAssertNil(reader.teardown())
        XCTAssertNil(try reader.keepAlive())
    }

    func testInBandParameterSetsAndLossRequireNewIDR() throws {
        var reader = try stream(sets: false)
        let sets: [UInt8] = [24, 0, 2, 103, 1, 0, 2, 104, 2, 0, 2, 101, 3]
        XCTAssertTrue(try reader.receive(response(3) + packet(1, [101, 1])).isEmpty)
        XCTAssertEqual(try reader.receive(packet(2, sets) + packet(3, [65, 4])).count, 2)
        XCTAssertTrue(try reader.receive(packet(4, [124, 129, 1], marker: false) + packet(6, [124, 65, 2])).isEmpty)
        XCTAssertTrue(try reader.receive(packet(7, [65, 1])).isEmpty)
        XCTAssertEqual(try reader.receive(packet(8, [101, 2])).count, 1)
    }

    func testRejectsUnexpectedChannelMalformedPacketsAndFailedNegotiation() throws {
        for invalid in [packet(1, [101], channel: 0), packet(1, [24, 0, 20, 1]), packet(1, [28, 5])] {
            var reader = try stream()
            XCTAssertThrowsError(try reader.receive(response(3) + invalid))
        }
        var reader = try stream()
        XCTAssertThrowsError(try reader.receive(Data("RTSP/1.0 503 Unavailable\r\nCSeq: 3\r\n\r\n".utf8)))
    }

    @MainActor
    func testReplacementAndDismissalDrainBothPlayersWithoutStaleReattach() async {
        let pair = AlignmentSessions()
        let oldID = UUID()
        let old = TestPlayback(samples: []), face = TestPlayback(samples: []), dtl = TestPlayback(samples: [])
        let hold: (Duration) async throws -> Void = { _ in try await Task.sleep(for: .seconds(30)) }
        func start(_ connection: PreviewConnection, _ playback: TestPlayback, owner: UUID = UUID()) async {
            await withCheckedContinuation { (started: CheckedContinuation<Void, Never>) in
                connection.connect(owner: owner, make: { _ in playback }, report: { _, _ in }, wait: { duration in
                    started.resume()
                    try await hold(duration)
                })
            }
        }
        await start(pair.face, old, owner: oldID)
        await start(pair.face, face)
        await start(pair.dtl, dtl)
        pair.face.stop(owner: oldID)
        XCTAssertEqual(old.stops, 1)
        XCTAssertEqual(face.stops, 0)
        var drained = false
        dtl.closing = Task { await Task.yield(); drained = true }
        await pair.release()
        XCTAssertTrue(drained)
        XCTAssertEqual(face.stops, 1)
        XCTAssertEqual(dtl.stops, 1)
        await pair.face.connect(make: { _ in face }, report: { _, _ in }).value
        XCTAssertEqual(face.starts, 1)
    }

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
        var engines: [PreviewEngine] = []
        let broken = TestPlayback(samples: [PreviewSample(displayedFrames: 0, buffering: false, failed: true,
                                                           bytes: 1024, decoded: 10, state: "error")])
        await failing.connect(make: { engine in
            engines.append(engine)
            return broken
        }, report: { state, message in
            XCTAssertNotEqual(state, .live)
            if state == .unavailable { XCTAssertTrue(message.contains("waiting for display")) }
        }, wait: { _ in await Task.yield() }).value
        XCTAssertTrue(healthyLive)
        XCTAssertEqual(engines, [.native, .vlc, .software])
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
    var closing: Task<Void, Never>?
    func stop() -> Task<Void, Never>? { stops += 1; return closing }
    func sample() -> PreviewSample {
        if advance { frame += 1; return PreviewSample(displayedFrames: frame, buffering: false, failed: false) }
        if samples.count > 1 { return samples.removeFirst() }
        return samples.first ?? PreviewSample(displayedFrames: 0, buffering: false, failed: false)
    }
}
