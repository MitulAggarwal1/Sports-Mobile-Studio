import CoreImage
import CoreMedia
import CoreVideo
import Foundation
import Network
import UIKit
import VideoToolbox

// One connection and decoder per angle. Consume one TCP chunk at a time so
// slow decoding cannot queue an unbounded number of frames behind the UI.
@MainActor
final class CameraRTSPPlayback: PreviewPlayback {
    private let connection: NWConnection
    private var stream: RTSPPreviewStream
    private let decoder = PreviewDecoder()
    private weak var view: UIImageView?
    private let onSize: @MainActor (CGSize) -> Void
    private var lastSize = CGSize.zero
    private var lastPing = 0.0
    private var stopped = false
    private var failure: String?
    private var pathDetail = ""
    private var bytes = 0
    private var decoded = 0
    private var displayed = 0

    init?(url: URL, view: UIImageView, onSize: @escaping @MainActor (CGSize) -> Void) {
        guard let host = url.host, let port = url.port.flatMap({ UInt16(exactly: $0) }),
              let endpointPort = NWEndpoint.Port(rawValue: port) else { return nil }
        self.view = view
        self.onSize = onSize
        stream = RTSPPreviewStream(url: url)
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        let parameters = NWParameters(tls: nil, tcp: tcp)
        connection = NWConnection(host: NWEndpoint.Host(host), port: endpointPort, using: parameters)
    }

    func start() {
        connection.stateUpdateHandler = { [weak self] state in
            MainActor.assumeIsolated {
                guard let self, !self.stopped else { return }
                switch state {
                case .ready:
                    self.pathDetail = self.connection.currentPath?.usesInterfaceType(.wifi) == true ? "Wi-Fi" : "TCP"
                    self.send(self.stream.describe())
                    self.receive()
                case .waiting(let error):
                    self.pathDetail = "Network waiting · \(error.localizedDescription). Check hotspot and Local Network access."
                case .failed(let error):
                    self.failure = "TCP failed · \(error.localizedDescription)"
                default: break
                }
            }
        }
        connection.start(queue: .main)
    }

    private func send(_ request: Data) {
        connection.send(content: request, completion: .contentProcessed { [weak self] error in
            MainActor.assumeIsolated {
                if let error { self?.failure = "RTSP send failed · \(error.localizedDescription)" }
            }
        })
    }

    private func receive() {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 32768) { [weak self] data, _, complete, error in
            Task { @MainActor [weak self] in
                guard let self, !self.stopped else { return }
                do {
                    if let data {
                        self.bytes += data.count
                        for event in try self.stream.receive(data) {
                            switch event {
                            case .send(let request):
                                self.send(request)
                            case .picture(let picture):
                                let image = try await self.decoder.decode(picture)
                                guard !self.stopped else { return }
                                self.decoded += 1
                                if let view = self.view, view.window != nil, !view.bounds.isEmpty {
                                    let size = CGSize(width: image.width, height: image.height)
                                    view.image = UIImage(cgImage: image)
                                    self.displayed += 1
                                    if size != self.lastSize {
                                        self.lastSize = size
                                        self.onSize(size)
                                    }
                                }
                            }
                        }
                    }
                    if let error { throw error }
                    if complete { throw RTSPPreviewError("Camera closed the RTSP connection") }
                    if self.failure == nil { self.receive() }
                } catch {
                    self.failure = "\(self.stream.stage) · \(error.localizedDescription)"
                }
            }
        }
    }

    func sample() -> PreviewSample {
        let now = ProcessInfo.processInfo.systemUptime
        if lastPing == 0 { lastPing = now }
        if stream.playing && now - lastPing >= 10 && failure == nil {
            do {
                if let ping = try stream.keepAlive() { send(ping) }
                lastPing = now
            } catch { failure = error.localizedDescription }
        }
        let state = "\(pathDetail) · \(failure ?? stream.stage) · \(stream.packets) RTP packets"
        return PreviewSample(displayedFrames: displayed, buffering: stream.packets > 0, failed: failure != nil,
                             bytes: stream.packets > 0 ? bytes : 0, decoded: decoded, state: state)
    }

    func stop() -> Task<Void, Never>? {
        stopped = true
        view?.image = nil
        connection.stateUpdateHandler = nil
        guard let request = stream.teardown(), case .ready = connection.state else {
            connection.forceCancel()
            return nil
        }
        // Stop receiving immediately. Give TEARDOWN one bounded write before
        // closing, even if a hotspot vanished without sending FIN.
        let socket = connection
        socket.send(content: request, completion: .contentProcessed { _ in socket.cancel() })
        return Task {
            let deadline = ProcessInfo.processInfo.systemUptime + 0.5
            while !Task.isCancelled && ProcessInfo.processInfo.systemUptime < deadline {
                if case .cancelled = socket.state { return }
                try? await Task.sleep(for: .milliseconds(10))
            }
            socket.forceCancel()
        }
    }
}

actor PreviewDecoder {
    private let context = CIContext(options: [.cacheIntermediates: false])
    private var session: VTDecompressionSession?
    private var format: CMVideoFormatDescription?
    private var sps = Data()
    private var pps = Data()

    deinit {
        if let session { VTDecompressionSessionInvalidate(session) }
    }

    private func check(_ status: OSStatus, _ operation: String) throws {
        if status != noErr { throw RTSPPreviewError("\(operation) failed (\(status))") }
    }

    private func configure(_ picture: PreviewPicture) throws {
        guard session == nil || picture.sps != sps || picture.pps != pps else { return }
        guard !picture.sps.isEmpty, !picture.pps.isEmpty else { throw RTSPPreviewError("Missing camera parameter sets") }
        if let session { VTDecompressionSessionInvalidate(session) }
        session = nil
        sps = picture.sps
        pps = picture.pps
        var description: CMVideoFormatDescription?
        let status = sps.withUnsafeBytes { (s: UnsafeRawBufferPointer) in
            pps.withUnsafeBytes { (p: UnsafeRawBufferPointer) in
                CMVideoFormatDescriptionCreateFromH264ParameterSets(
                    allocator: kCFAllocatorDefault, parameterSetCount: 2,
                    parameterSetPointers: [s.bindMemory(to: UInt8.self).baseAddress!, p.bindMemory(to: UInt8.self).baseAddress!],
                    parameterSetSizes: [s.count, p.count], nalUnitHeaderLength: 4, formatDescriptionOut: &description)
            }
        }
        try check(status, "H.264 format")
        guard let description else { throw RTSPPreviewError("Missing H.264 format") }
        format = description
        let attributes = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA] as CFDictionary
        var created: VTDecompressionSession?
        try check(VTDecompressionSessionCreate(allocator: kCFAllocatorDefault, formatDescription: description,
                                              decoderSpecification: nil, imageBufferAttributes: attributes,
                                              outputCallback: nil, decompressionSessionOut: &created), "VideoToolbox session")
        session = created
    }

    func decode(_ picture: PreviewPicture) throws -> CGImage {
        guard !picture.avcc.isEmpty else { throw RTSPPreviewError("Empty frame") }
        try configure(picture)
        guard let session, let format else { throw RTSPPreviewError("Decoder unavailable") }
        var block: CMBlockBuffer?
        let count = picture.avcc.count
        try check(CMBlockBufferCreateWithMemoryBlock(allocator: kCFAllocatorDefault, memoryBlock: nil, blockLength: count,
                                                    blockAllocator: kCFAllocatorDefault, customBlockSource: nil,
                                                    offsetToData: 0, dataLength: count, flags: 0, blockBufferOut: &block), "Video buffer")
        guard let block else { throw RTSPPreviewError("Missing video buffer") }
        try picture.avcc.withUnsafeBytes { raw in
            try check(CMBlockBufferReplaceDataBytes(with: raw.baseAddress!, blockBuffer: block,
                                                    offsetIntoDestination: 0, dataLength: count), "Frame copy")
        }
        var sample: CMSampleBuffer?
        var timing = CMSampleTimingInfo(duration: .invalid, presentationTimeStamp: CMTime(value: Int64(picture.timestamp), timescale: 90000),
                                        decodeTimeStamp: .invalid)
        try check(CMSampleBufferCreateReady(allocator: kCFAllocatorDefault, dataBuffer: block, formatDescription: format,
                                           sampleCount: 1, sampleTimingEntryCount: 1, sampleTimingArray: &timing,
                                           sampleSizeEntryCount: 1, sampleSizeArray: [count], sampleBufferOut: &sample), "Video sample")
        guard let sample else { throw RTSPPreviewError("Missing video sample") }
        // Empty flags guarantee synchronous output. This actor runs off the UI thread.
        var pixel: CVImageBuffer?
        var result: OSStatus = noErr
        try check(VTDecompressionSessionDecodeFrame(session, sampleBuffer: sample, flags: [], infoFlagsOut: nil) {
            status, _, image, _, _ in
            result = status
            pixel = image
        }, "H.264 decode")
        try check(result, "H.264 output")
        guard let pixel else { throw RTSPPreviewError("Decoder produced no image") }
        let image = CIImage(cvPixelBuffer: pixel)
        guard let frame = context.createCGImage(image, from: image.extent) else { throw RTSPPreviewError("Image conversion failed") }
        return frame
    }
}
