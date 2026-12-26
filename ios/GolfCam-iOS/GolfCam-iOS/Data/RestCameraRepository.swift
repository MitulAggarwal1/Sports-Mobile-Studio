import Foundation

struct HTTPResult<Value: Sendable>: Sendable {
    let statusCode: Int
    let value: Value
}

protocol CameraHTTPClient: Sendable {
    func device(at baseURL: URL) async throws -> HTTPResult<DeviceIdentityResponse>
    func updateRole(at baseURL: URL, role: CameraRole) async throws -> HTTPResult<DeviceRoleUpdateResponse>
    func health(at baseURL: URL) async throws -> HealthResponse
    func status(at baseURL: URL) async throws -> HTTPResult<StatusResponse>
    func startRecording(at baseURL: URL) async throws -> HTTPResult<RecordResponse>
    func stopRecording(at baseURL: URL) async throws -> HTTPResult<RecordResponse>
    func latest(at baseURL: URL) async throws -> HTTPResult<LatestResponse>
    func reset(at baseURL: URL) async throws
    func config(at baseURL: URL) async throws -> HTTPResult<CameraConfig>
    func updateConfig(at baseURL: URL, config: CameraConfig) async throws -> HTTPResult<UpdateCameraConfigResponse>
    func downloadLatest(from baseURL: URL, to partURL: URL, role: CameraRole) async throws -> Int64
}

extension CameraHTTPClient {
    func device(at baseURL: URL) async throws -> HTTPResult<DeviceIdentityResponse> {
        throw GolfCamError.provisioning("Device identity is unavailable")
    }

    func updateRole(at baseURL: URL, role: CameraRole) async throws -> HTTPResult<DeviceRoleUpdateResponse> {
        throw GolfCamError.provisioning("Device role updates are unavailable")
    }

    func config(at baseURL: URL) async throws -> HTTPResult<CameraConfig> {
        throw GolfCamError.camera(stage: "Configuration", role: .face, message: "Camera configuration is unavailable")
    }

    func updateConfig(at baseURL: URL, config: CameraConfig) async throws -> HTTPResult<UpdateCameraConfigResponse> {
        throw GolfCamError.camera(stage: "Configuration", role: .face, message: "Camera configuration is unavailable")
    }
}

final class URLSessionCameraClient: CameraHTTPClient, @unchecked Sendable {
    static let shared = URLSessionCameraClient()

    private let session: URLSession
    private let decoder: JSONDecoder
    private let encoder: JSONEncoder

    init(session: URLSession = .shared) {
        self.session = session
        decoder = JSONDecoder()
        encoder = JSONEncoder()
    }

    func device(at baseURL: URL) async throws -> HTTPResult<DeviceIdentityResponse> {
        try await json(baseURL: baseURL, path: "device")
    }

    func updateRole(at baseURL: URL, role: CameraRole) async throws -> HTTPResult<DeviceRoleUpdateResponse> {
        try await json(baseURL: baseURL, path: "device/role", method: "PUT", body: encoder.encode(DeviceRoleRequest(role: role)))
    }

    func health(at baseURL: URL) async throws -> HealthResponse {
        let result: HTTPResult<HealthResponse> = try await json(baseURL: baseURL, path: "health")
        return result.value
    }

    func status(at baseURL: URL) async throws -> HTTPResult<StatusResponse> {
        try await json(baseURL: baseURL, path: "status")
    }

    func startRecording(at baseURL: URL) async throws -> HTTPResult<RecordResponse> {
        try await json(baseURL: baseURL, path: "record/start", method: "POST")
    }

    func stopRecording(at baseURL: URL) async throws -> HTTPResult<RecordResponse> {
        try await json(baseURL: baseURL, path: "record/stop", method: "POST")
    }

    func latest(at baseURL: URL) async throws -> HTTPResult<LatestResponse> {
        try await json(baseURL: baseURL, path: "latest")
    }

    func reset(at baseURL: URL) async throws {
        var request = URLRequest(url: endpoint(baseURL, "reset"))
        request.httpMethod = "POST"
        request.timeoutInterval = 10
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        guard (200...299).contains(http.statusCode) else {
            throw GolfCamError.http(stage: "Reset", role: nil, code: http.statusCode, message: String(data: data, encoding: .utf8) ?? "server rejected reset")
        }
    }

    func config(at baseURL: URL) async throws -> HTTPResult<CameraConfig> {
        try await json(baseURL: baseURL, path: "config")
    }

    func updateConfig(at baseURL: URL, config: CameraConfig) async throws -> HTTPResult<UpdateCameraConfigResponse> {
        try await json(baseURL: baseURL, path: "config", method: "PUT", body: encoder.encode(config))
    }

    func downloadLatest(from baseURL: URL, to partURL: URL, role: CameraRole) async throws -> Int64 {
        var lastTransientError: Error?
        for attempt in 0..<4 {
            try Task.checkCancellation()
            try? FileManager.default.removeItem(at: partURL)
            do {
                var request = URLRequest(url: endpoint(baseURL, "download/latest"))
                request.timeoutInterval = 120
                request.httpMethod = "GET"
                let (temporaryURL, response) = try await session.download(for: request)
                guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
                guard (200...299).contains(http.statusCode) else {
                    throw GolfCamError.http(stage: "Downloading", role: role, code: http.statusCode, message: "server rejected download")
                }
                let expected = response.expectedContentLength
                if expected >= 0 && expected < 100_000 { throw GolfCamError.undersized(role: role, bytes: expected) }
                try FileManager.default.moveItem(at: temporaryURL, to: partURL)
                let bytes = Int64((try partURL.resourceValues(forKeys: [.fileSizeKey])).fileSize ?? 0)
                guard bytes >= 100_000 else { throw GolfCamError.undersized(role: role, bytes: bytes) }
                return bytes
            } catch let error as GolfCamError {
                try? FileManager.default.removeItem(at: partURL)
                throw error
            } catch let error as URLError where Self.isTransient(error) {
                try? FileManager.default.removeItem(at: partURL)
                lastTransientError = error
                guard attempt < 3 else { break }
                let backoff: [Duration] = [.seconds(1), .seconds(2), .seconds(4)]
                try await Task.sleep(for: backoff[attempt])
            } catch {
                try? FileManager.default.removeItem(at: partURL)
                throw error
            }
        }
        throw GolfCamError.camera(stage: "Downloading", role: role, message: lastTransientError?.localizedDescription ?? "connection failed")
    }

    private func json<T: Decodable & Sendable>(
        baseURL: URL,
        path: String,
        method: String = "GET",
        body: Data? = nil
    ) async throws -> HTTPResult<T> {
        var request = URLRequest(url: endpoint(baseURL, path))
        request.httpMethod = method
        request.httpBody = body
        request.timeoutInterval = 10
        if body != nil { request.setValue("application/json", forHTTPHeaderField: "Content-Type") }
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        guard (200...299).contains(http.statusCode) else {
            let message = String(data: data, encoding: .utf8) ?? "No error body"
            throw GolfCamError.http(stage: path.capitalized, role: nil, code: http.statusCode, message: message)
        }
        return HTTPResult(statusCode: http.statusCode, value: try decoder.decode(T.self, from: data))
    }

    private func endpoint(_ baseURL: URL, _ path: String) -> URL {
        path.split(separator: "/").reduce(baseURL) { $0.appending(path: String($1)) }
    }

    private static func isTransient(_ error: URLError) -> Bool {
        [.timedOut, .networkConnectionLost, .cannotConnectToHost, .cannotFindHost, .notConnectedToInternet, .dnsLookupFailed].contains(error.code)
    }
}

actor RestCameraRepository: CameraRepository {
    private let urls: CameraURLs
    private let client: CameraHTTPClient
    private let captureBank: CaptureBank
    private var captureActive = false
    private var starts: [CameraRole: StartObservation] = [:]
    private struct StartObservation {
        let timestamp: Double?
        let lower: Double
        let upper: Double
    }
    private let pollInterval: Duration
    private let timeout: Duration

    init(
        urls: CameraURLs,
        client: CameraHTTPClient = URLSessionCameraClient.shared,
        captureBank: CaptureBank,
        pollInterval: Duration = .milliseconds(750),
        timeout: Duration = .seconds(45)
    ) {
        self.urls = urls
        self.client = client
        self.captureBank = captureBank
        self.pollInterval = pollInterval
        self.timeout = timeout
    }

    func discover() async -> [CameraUnit] {
        await withTaskGroup(of: CameraUnit?.self) { group in
            for role in CameraRole.allCases {
                guard let url = urls[role] else { continue }
                group.addTask { await Self.readiness(role: role, url: url, client: self.client) }
            }
            var cameras: [CameraUnit] = []
            for await unit in group { if let unit { cameras.append(unit) } }
            return cameras.sorted { $0.role.rawValue < $1.role.rawValue }
        }
    }

    func startRecording(progress: @escaping @Sendable (CaptureStage) async -> Void) async throws {
        guard !captureActive else { throw GolfCamError.captureInProgress }
        guard let faceURL = urls.face, let dtlURL = urls.dtl else { throw GolfCamError.invalidURL("Missing camera URL") }
        captureActive = true
        await progress(.preparing)
        do {
            starts = try await paired(faceURL, dtlURL) { try await self.startAndConfirm(role: $0, url: $1) }
            await progress(.recording)
        } catch {
            _ = try? await paired(faceURL, dtlURL) { _, url in try? await self.client.stopRecording(at: url) }
            captureActive = false
            starts = [:]
            throw error
        }
    }

    private func paired<T: Sendable>(_ face: URL, _ dtl: URL,
                                     operation: @escaping @Sendable (CameraRole, URL) async throws -> T) async throws -> [CameraRole: T] {
        try await withThrowingTaskGroup(of: (CameraRole, T).self) { group in
            for (role, url) in [(CameraRole.face, face), (.dtl, dtl)] {
                group.addTask { (role, try await operation(role, url)) }
            }
            var results: [CameraRole: T] = [:]
            for try await (role, result) in group { results[role] = result }
            return results
        }
    }

    func stopRecording(progress: @escaping @Sendable (CaptureStage) async -> Void) async throws -> GolfSession {
        guard captureActive else { throw GolfCamError.noActiveCapture }
        defer { captureActive = false; starts = [:] }
        guard let faceURL = urls.face, let dtlURL = urls.dtl else { throw GolfCamError.invalidURL("Missing camera URL") }
        await progress(.finalizing)
        let statuses = try await finalizeRecordings(faceURL: faceURL, dtlURL: dtlURL, progress: progress)
        return try await downloadPair(faceURL: faceURL, dtlURL: dtlURL, finalStatuses: statuses, progress: progress)
    }

    private func finalizeRecordings(faceURL: URL, dtlURL: URL,
                                    progress: @escaping @Sendable (CaptureStage) async -> Void) async throws -> [CameraRole: StatusResponse] {
        _ = try await paired(faceURL, dtlURL) { try await self.stopWithRetries(role: $0, url: $1) }
        return try await withThrowingTaskGroup(of: (CameraRole, StatusResponse).self) { group in
            var statuses: [CameraRole: StatusResponse] = [:]
            for (role, url) in [(CameraRole.face, faceURL), (.dtl, dtlURL)] {
                group.addTask { (role, try await self.pollUntilReady(role: role, url: url, progress: progress)) }
            }
            group.addTask { try await Task.sleep(for: self.timeout); throw GolfCamError.timeout }
            for _ in CameraRole.allCases {
                if let (role, status) = try await group.next() { statuses[role] = status }
            }
            group.cancelAll()
            return statuses
        }
    }

    private func downloadPair(faceURL: URL, dtlURL: URL, finalStatuses: [CameraRole: StatusResponse],
                              progress: @escaping @Sendable (CaptureStage) async -> Void) async throws -> GolfSession {
        await progress(.downloading)
        let captureID = ISO8601DateFormatter().string(from: Date()).replacingOccurrences(of: ":", with: "-")
        let directory = captureBank.root.appending(path: captureID, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let facePart = directory.appending(path: "face.mp4.part")
        let dtlPart = directory.appending(path: "dtl.mp4.part")
        do {
            _ = try await paired(faceURL, dtlURL) { role, url in
                try await self.client.downloadLatest(from: url, to: role == .face ? facePart : dtlPart, role: role)
            }
            let face = try finalize(part: facePart, role: .face)
            let dtl = try finalize(part: dtlPart, role: .dtl)
            var timing = CaptureTimingMetadata(
                faceRecordingStartedAtSeconds: finalStatuses[.face]?.recordingStartedAt ?? starts[.face]?.timestamp,
                dtlRecordingStartedAtSeconds: finalStatuses[.dtl]?.recordingStartedAt ?? starts[.dtl]?.timestamp,
                faceFirstFrameCapturedAtSeconds: finalStatuses[.face]?.firstFrameCapturedAt,
                dtlFirstFrameCapturedAtSeconds: finalStatuses[.dtl]?.firstFrameCapturedAt
            )
            if let f = starts[.face], let d = starts[.dtl],
               f.timestamp != nil, d.timestamp != nil,
               f.timestamp == timing.faceRecordingStartedAtSeconds, d.timestamp == timing.dtlRecordingStartedAtSeconds {
                timing.observedOffsetLow = f.lower - d.upper
                timing.observedOffsetHigh = f.upper - d.lower
            }
            try JSONEncoder().encode(timing).write(to: directory.appending(path: "timing.json"), options: .atomic)
            await progress(.ready)
            var session = GolfSession(id: captureID, faceVideoURL: face, dtlVideoURL: dtl, rawTiming: timing)
            let warnings = CameraRole.allCases.compactMap { role in
                finalStatuses[role]?.previewError.map { "\(role.title): \($0)" }
            }
            if !warnings.isEmpty { session.previewWarning = warnings.joined(separator: "\n") }
            return session
        } catch {
            try? FileManager.default.removeItem(at: directory)
            throw error
        }
    }

    private func pollUntilReady(
        role: CameraRole,
        url: URL,
        progress: @escaping @Sendable (CaptureStage) async -> Void
    ) async throws -> StatusResponse {
        while !Task.isCancelled {
            let status = try await client.status(at: url).value
            if status.state?.lowercased() == "error" {
                let detail = status.error ?? status.message ?? "camera entered error state"
                throw GolfCamError.camera(stage: "Polling", role: role, message: detail)
            }
            if status.hasLatestVideo { return status }
            if status.state?.lowercased() == "processing" { await progress(.processing) }
            try await Task.sleep(for: pollInterval)
        }
        throw CancellationError()
    }

    private func startAndConfirm(role: CameraRole, url: URL) async throws -> StartObservation {
        var lower = ProcessInfo.processInfo.systemUptime
        let response = try await startWithBusyRetry(role: role, url: url)
        guard response.statusCode == 202, response.value.accepted else {
            throw GolfCamError.camera(stage: "Preparing", role: role, message: response.value.error ?? "record start rejected")
        }
        let accepted = ProcessInfo.processInfo.systemUptime
        var launch: StartObservation?
        repeat {
            let requested = ProcessInfo.processInfo.systemUptime
            let status = try await client.status(at: url).value
            let received = ProcessInfo.processInfo.systemUptime
            if status.state?.lowercased() == "error" {
                throw GolfCamError.camera(stage: "Starting", role: role, message: status.error ?? status.message ?? "camera error")
            }
            if status.state?.lowercased() == "recording" {
                // Bracket launch publication only. The extra wait for actual encoder
                // output must not widen the phone bounds used for legacy timing.
                if status.recordingStartedAt != nil && launch == nil {
                    launch = StartObservation(timestamp: status.recordingStartedAt, lower: lower, upper: received)
                }
                if status.recordingActive == nil {
                    if let launch { return launch }
                    if received >= accepted + 3 { return StartObservation(timestamp: nil, lower: lower, upper: received) }
                } else if status.recordingActive == true, let launch {
                    return launch
                }
                lower = requested
            }
            if received >= accepted + (status.recordingActive == nil ? 3 : 15) { break }
            try await Task.sleep(for: .milliseconds(launch == nil ? 40 : 150))
        } while true
        throw GolfCamError.camera(stage: "Starting", role: role, message: "Camera did not confirm recording output. Check MediaMTX release and encoder logs.")
    }

    private func startWithBusyRetry(role: CameraRole, url: URL) async throws -> HTTPResult<RecordResponse> {
        for attempt in 0..<3 {
            do { return try await client.startRecording(at: url) }
            catch let error as GolfCamError {
                if case .http(_, _, 409, let message) = error,
                   message.localizedCaseInsensitiveContains("busy"), attempt < 2 {
                    try await Task.sleep(for: .milliseconds(500))
                    continue
                }
                throw error
            }
        }
        throw GolfCamError.camera(stage: "Preparing", role: role, message: "camera remained busy")
    }

    private func stopWithRetries(role: CameraRole, url: URL) async throws -> HTTPResult<RecordResponse> {
        var lastError: Error?
        for attempt in 0..<3 {
            do {
                let result = try await client.stopRecording(at: url)
                guard (200...299).contains(result.statusCode) && result.value.accepted else {
                    // A previous stop response may have been lost. Only accept a
                    // completed file when it belongs to this confirmed launch.
                    let status = try await client.status(at: url).value
                    if status.hasLatestVideo, let stamp = starts[role]?.timestamp, stamp == status.recordingStartedAt {
                        return result
                    }
                    if let detail = status.error ?? result.value.error {
                        throw GolfCamError.camera(stage: "Stopping", role: role, message: detail)
                    }
                    throw GolfCamError.camera(stage: "Stopping", role: role, message: "Record stop rejected. Camera state: \(status.state ?? "unknown").")
                }
                return result
            } catch {
                lastError = error
                if attempt < 2 { try await Task.sleep(for: .milliseconds(500 * (attempt + 1))) }
            }
        }
        throw lastError ?? GolfCamError.camera(stage: "Stopping", role: role, message: "stop failed")
    }

    private func finalize(part: URL, role: CameraRole) throws -> URL {
        let final = part.deletingPathExtension()
        guard FileManager.default.fileExists(atPath: part.path) else { throw GolfCamError.saving(role: role, message: "partial file is missing") }
        try? FileManager.default.removeItem(at: final)
        do { try FileManager.default.moveItem(at: part, to: final) }
        catch { throw GolfCamError.saving(role: role, message: error.localizedDescription) }
        return final
    }

    private static func readiness(role: CameraRole, url: URL, client: CameraHTTPClient) async -> CameraUnit? {
        do {
            async let health = client.health(at: url)
            async let status = client.status(at: url)
            let (h, s) = try await (health, status.value)
            guard h.role == role else { return nil }
            let error = s.state?.lowercased() == "error" ? (s.error ?? s.message ?? "Camera error") : nil
            return CameraUnit(role: role, baseURL: url, hostname: h.hostname, healthy: h.ok, ready: h.ok && s.isReadyForCapture && error == nil, state: s.state ?? "unknown", error: error)
        } catch { return nil }
    }
}
