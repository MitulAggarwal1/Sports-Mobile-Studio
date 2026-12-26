import Foundation

// Camera-specific RTSP/1.0 reader. Exactly one video track, no audio, UDP
// sockets or outbound interleaved packets. One instance per TCP connection.
struct RTSPPreviewError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

struct PreviewPicture: Sendable {
    let sps: Data
    let pps: Data
    let avcc: Data
    let timestamp: UInt32
    let keyframe: Bool
}

struct RTSPPreviewStream {
    enum Event {
        case send(Data)
        case picture(PreviewPicture)
    }

    let url: URL
    private var buffer = Data()
    private var cseq = 0
    private var pending: String?
    private var session: String?
    private var rtpChannel: UInt8 = 0
    private var rtcpChannel: UInt8 = 1
    private var payloadType: UInt8 = 0
    private var video = PreviewH264()
    private(set) var packets = 0
    private(set) var playing = false
    private(set) var stage = "TCP connecting"

    init(url: URL) { self.url = url }

    private mutating func request(_ method: String, target: String? = nil, headers: [String] = []) -> Data {
        cseq += 1
        pending = method
        var lines = ["\(method) \(target ?? url.absoluteString) RTSP/1.0", "CSeq: \(cseq)", "User-Agent: GolfCam/10"]
        if let session { lines.append("Session: \(session)") }
        return Data(((lines + headers).joined(separator: "\r\n") + "\r\n\r\n").utf8)
    }

    mutating func describe() -> Data {
        stage = "TCP connected · DESCRIBE"
        return request("DESCRIBE", headers: ["Accept: application/sdp"])
    }

    mutating func keepAlive() throws -> Data? {
        guard playing else { return nil }
        guard pending == nil else { throw RTSPPreviewError("RTSP keepalive timed out") }
        return request("OPTIONS")
    }

    mutating func teardown() -> Data? {
        guard session != nil else { return nil }
        playing = false
        let message = request("TEARDOWN")
        session = nil
        return message
    }

    // TCP can split any header or concatenate control replies, RTP and RTCP.
    mutating func receive(_ bytes: Data) throws -> [Event] {
        buffer.append(bytes)
        var events: [Event] = []
        while !buffer.isEmpty {
            let start = buffer.startIndex
            if buffer[start] == 0x24 {
                guard buffer.count >= 4 else { break }
                let channel = buffer[start + 1]
                let length = Int(buffer[start + 2]) * 256 + Int(buffer[start + 3])
                guard buffer.count >= length + 4 else { break }
                defer { buffer.removeFirst(length + 4) }
                if channel == rtcpChannel { continue }
                guard playing, channel == rtpChannel else { throw RTSPPreviewError("Unexpected RTP channel \(channel)") }
                let packet = Array(buffer[(start + 4)..<(start + 4 + length)])
                packets += 1
                if let picture = try video.consume(packet, payloadType: payloadType) {
                    stage = "PLAY · RTP/TCP \(rtpChannel)-\(rtcpChannel)"
                    events.append(.picture(picture))
                } else if video.waitingForIDR {
                    stage = "PLAY · waiting for SPS, PPS and IDR"
                }
                continue
            }

            guard let delimiter = buffer.range(of: Data([13, 10, 13, 10])) else {
                if buffer.count > 16384 { throw RTSPPreviewError("RTSP header too large") }
                break
            }
            let header = String(decoding: buffer[..<delimiter.lowerBound], as: UTF8.self)
            let lines = header.components(separatedBy: "\r\n")
            var fields: [String: String] = [:]
            for line in lines.dropFirst() {
                guard let split = line.firstIndex(of: ":") else { continue }
                fields[line[..<split].lowercased()] = line[line.index(after: split)...].trimmingCharacters(in: .whitespaces)
            }
            guard let size = Int(fields["content-length"] ?? "0"), (0...65536).contains(size) else {
                throw RTSPPreviewError("Invalid RTSP body length")
            }
            let end = delimiter.upperBound + size
            guard end <= buffer.endIndex else { break }
            let body = String(decoding: buffer[delimiter.upperBound..<end], as: UTF8.self)
            buffer.removeSubrange(start..<end)
            guard let method = pending, fields["cseq"] == String(cseq) else {
                throw RTSPPreviewError("RTSP response sequence mismatch")
            }
            pending = nil
            guard lines[0].hasPrefix("RTSP/1.0 200 ") else {
                throw RTSPPreviewError("\(method) failed · \(lines[0].prefix(100))")
            }
            switch method {
            case "DESCRIBE":
                let track = try configure(sdp: body, base: fields["content-base"])
                stage = "SETUP · H.264 over TCP"
                events.append(.send(request("SETUP", target: track, headers: ["Transport: RTP/AVP/TCP;unicast;interleaved=0-1"])))
            case "SETUP":
                let transport = (fields["transport"] ?? "").lowercased().components(separatedBy: ";").map { $0.trimmingCharacters(in: .whitespaces) }
                guard transport.first == "rtp/avp/tcp", let pair = transport.first(where: { $0.hasPrefix("interleaved=") }),
                      let token = fields["session"]?.components(separatedBy: ";").first, !token.isEmpty,
                      token.utf8.allSatisfy({ (33...126).contains($0) }) else {
                    throw RTSPPreviewError("SETUP did not establish an interleaved session")
                }
                let channels = pair.dropFirst("interleaved=".count).split(separator: "-")
                guard channels.count == 2, let rtp = UInt8(channels[0]), let rtcp = UInt8(channels[1]), rtp != rtcp else {
                    throw RTSPPreviewError("Invalid RTP/RTCP channels")
                }
                rtpChannel = rtp
                rtcpChannel = rtcp
                session = token
                stage = "PLAY · RTP/TCP \(rtp)-\(rtcp)"
                events.append(.send(request("PLAY")))
            case "PLAY":
                playing = true
                stage = "PLAY accepted · waiting for video"
            default: break // OPTIONS
            }
        }
        return events
    }

    private mutating func configure(sdp: String, base: String?) throws -> String {
        let lines = sdp.components(separatedBy: .newlines).filter { !$0.isEmpty }
        guard let start = lines.firstIndex(where: { $0.hasPrefix("m=video ") }) else {
            throw RTSPPreviewError("No video track in SDP")
        }
        let track = lines.dropFirst(start + 1).prefix { !$0.hasPrefix("m=") }
        guard let map = track.first(where: { $0.hasPrefix("a=rtpmap:") && $0.uppercased().hasSuffix(" H264/90000") }),
              let payload = map.dropFirst("a=rtpmap:".count).split(separator: " ").first.flatMap({ UInt8($0) }),
              let line = track.first(where: { $0.hasPrefix("a=control:") }) else {
            throw RTSPPreviewError("Missing H.264 mapping or control URL in SDP")
        }
        payloadType = payload
        if let fmtp = track.first(where: { $0.hasPrefix("a=fmtp:\(payload) ") }),
           let range = fmtp.range(of: "sprop-parameter-sets=") {
            let list = fmtp[range.upperBound...].prefix { $0 != ";" }
            for value in list.split(separator: ",") {
                if let nal = Data(base64Encoded: String(value)) { video.configure(nal) }
            }
        }
        let control = String(line.dropFirst("a=control:".count))
        let root = base ?? url.absoluteString
        let absolute = control.hasPrefix("rtsp://") ? control : (root.hasSuffix("/") ? root : root + "/") + control
        guard !control.isEmpty, absolute.utf8.allSatisfy({ (33...126).contains($0) }),
              let target = URL(string: absolute), target.scheme == "rtsp",
              target.host == url.host, target.port == url.port else { throw RTSPPreviewError("Invalid camera track URL") }
        return absolute
    }
}

// RFC 6184 non-interleaved H.264 packetization over RTSP's interleaved TCP.
// Never submit an incomplete access unit or a predictive frame after loss.
private struct PreviewH264 {
    private var sps: Data?
    private var pps: Data?
    private var sequence: UInt16?
    private var timestamp: UInt32?
    private var fragment = Data()
    private var sample = Data()
    private var idr = false
    private(set) var waitingForIDR = true

    mutating func configure(_ data: Data) {
        guard let header = data.first else { return }
        switch header & 31 {
        case 7 where sps != data: sps = data; waitingForIDR = true
        case 8 where pps != data: pps = data; waitingForIDR = true
        default: break
        }
    }

    private mutating func discard() {
        fragment.removeAll()
        sample.removeAll()
        idr = false
        waitingForIDR = true
    }

    private mutating func append(_ nal: Data) {
        guard let byte = nal.first else { return }
        switch byte & 31 {
        case 7, 8: configure(nal)
        case 1, 5:
            if byte & 31 == 5 { idr = true }
            var size = UInt32(nal.count).bigEndian
            withUnsafeBytes(of: &size) { sample.append(contentsOf: $0) }
            sample.append(nal)
        default: break // AUD, SEI and filler
        }
    }

    mutating func consume(_ packet: [UInt8], payloadType: UInt8) throws -> PreviewPicture? {
        guard packet.count >= 12, packet[0] >> 6 == 2, packet[1] & 127 == payloadType else {
            throw RTSPPreviewError("Invalid RTP header or H.264 payload type")
        }
        func word(_ i: Int) -> Int { Int(packet[i]) * 256 + Int(packet[i + 1]) }
        var start = 12 + Int(packet[0] & 15) * 4
        if packet[0] & 0x10 != 0 {
            guard start + 4 <= packet.count else { throw RTSPPreviewError("Truncated RTP extension") }
            start += 4 + 4 * word(start + 2)
        }
        let end = packet.count - (packet[0] & 0x20 == 0 ? 0 : Int(packet[packet.count - 1]))
        guard start < end else { throw RTSPPreviewError("Missing RTP video payload") }
        let seq = UInt16(word(2))
        let pts = UInt32(word(4)) << 16 | UInt32(word(6))
        if let sequence, sequence &+ 1 != seq { discard() }
        if pts != timestamp && (!fragment.isEmpty || !sample.isEmpty) { discard() }
        sequence = seq
        timestamp = pts
        let kind = packet[start] & 31
        if kind != 28 && !fragment.isEmpty { discard() }
        switch kind {
        case 1...23:
            append(Data(packet[start..<end]))
        case 24: // STAP-A
            var i = start + 1
            while i < end {
                guard i + 2 <= end else { throw RTSPPreviewError("Truncated STAP-A") }
                let length = word(i)
                i += 2
                guard length > 0, i + length <= end else { throw RTSPPreviewError("Invalid STAP-A length") }
                append(Data(packet[i..<(i + length)]))
                i += length
            }
        case 28: // FU-A
            guard start + 2 < end else { throw RTSPPreviewError("Truncated FU-A") }
            let flags = packet[start + 1]
            let header = (packet[start] & 0xe0) | (flags & 31)
            if flags & 0x80 != 0 {
                if !fragment.isEmpty { discard() }
                fragment.append(header)
            }
            guard fragment.first == header else { discard(); return nil }
            fragment.append(contentsOf: packet[(start + 2)..<end])
            if flags & 0x40 != 0 {
                append(fragment)
                fragment = Data()
            }
        default: throw RTSPPreviewError("Unsupported H.264 packet type \(kind)")
        }
        guard sample.count + fragment.count <= 2_000_000 else { throw RTSPPreviewError("Preview frame too large") }
        guard packet[1] & 0x80 != 0 else { return nil }
        guard fragment.isEmpty else { discard(); return nil }
        defer { sample = Data(); idr = false }
        guard let sps, let pps, !sample.isEmpty, !waitingForIDR || idr else { return nil }
        waitingForIDR = false
        return PreviewPicture(sps: sps, pps: pps, avcc: sample, timestamp: pts, keyframe: idr)
    }
}
