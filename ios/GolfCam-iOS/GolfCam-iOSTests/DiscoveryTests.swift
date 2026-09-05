import Foundation
import XCTest
@testable import GolfCam_iOS

final class DiscoveryTests: XCTestCase {
    func testCachedCamerasSucceedWithoutSubnetScan() async {
        let face = URL(string: "http://10.0.0.10:8080")!
        let dtl = URL(string: "http://10.0.0.11:8080")!
        let probe = MockPortProbe(open: [])
        let discovery = CameraDiscovery(
            subnetProvider: MockSubnetProvider(result: .failure(GolfCamError.noWiFi)),
            portProbe: probe,
            client: MockCameraClient(cameras: [face: .face, dtl: .dtl]),
            concurrency: 4
        )
        let result = await discovery.discover(
            cached: CameraURLs(face: face, dtl: dtl),
            configured: CameraURLs(),
            progress: { _ in }
        )
        XCTAssertEqual(Set(result.cameras.keys), Set(CameraRole.allCases))
        XCTAssertEqual(result.scanned, 0)
        let calls = await probe.calls
        XCTAssertEqual(calls, 0)
    }

    func testConfiguredPartialFallsBackToSubnetAndFindsMissingRole() async {
        let face = URL(string: "http://192.168.1.10:8080")!
        let missingConfiguredDTL = URL(string: "http://192.168.1.11:8080")!
        let discoveredDTL = URL(string: "http://192.168.1.22:8080")!
        let probe = MockPortProbe(open: ["192.168.1.22"])
        let discovery = CameraDiscovery(
            subnetProvider: MockSubnetProvider(result: .success(ActiveSubnet(address: 0xC0A8_0164, prefixLength: 24))),
            portProbe: probe,
            client: MockCameraClient(cameras: [face: .face, discoveredDTL: .dtl]),
            concurrency: 16
        )
        let result = await discovery.discover(
            cached: CameraURLs(),
            configured: CameraURLs(face: face, dtl: missingConfiguredDTL),
            progress: { _ in }
        )
        XCTAssertEqual(result.urls.face, face)
        XCTAssertEqual(result.urls.dtl, discoveredDTL)
        XCTAssertGreaterThan(result.scanned, 0)
        XCTAssertEqual(result.portMatches, 1)
    }
}

private struct MockSubnetProvider: ActiveSubnetProviding {
    let result: Result<ActiveSubnet, GolfCamError>
    func activeWiFiSubnet() throws -> ActiveSubnet { try result.get() }
}

private actor MockPortProbe: PortProbing {
    let open: Set<String>
    private(set) var calls = 0
    init(open: Set<String>) { self.open = open }
    func isOpen(host: String, port: UInt16) async -> Bool {
        calls += 1
        return port == 8080 && open.contains(host)
    }
}

private struct MockCameraClient: CameraHTTPClient {
    let cameras: [URL: CameraRole]

    func health(at baseURL: URL) async throws -> HealthResponse {
        guard let role = cameras[baseURL] else { throw URLError(.cannotConnectToHost) }
        return HealthResponse(apiVersion: "1", hostname: role == .face ? "golfcam1" : "golfcam2", ok: true, role: role)
    }

    func status(at baseURL: URL) async throws -> HTTPResult<StatusResponse> {
        guard let role = cameras[baseURL] else { throw URLError(.cannotConnectToHost) }
        return HTTPResult(statusCode: 200, value: StatusResponse(role: role, state: "ready", latestAvailable: true, error: nil, message: nil, ready: true, busy: false))
    }

    func startRecording(at baseURL: URL) async throws -> HTTPResult<RecordResponse> {
        HTTPResult(statusCode: 202, value: RecordResponse(accepted: true, sessionId: "test", error: nil))
    }

    func stopRecording(at baseURL: URL) async throws -> HTTPResult<RecordResponse> {
        HTTPResult(statusCode: 202, value: RecordResponse(accepted: true, sessionId: "test", error: nil))
    }

    func latest(at baseURL: URL) async throws -> HTTPResult<LatestResponse> {
        HTTPResult(statusCode: 200, value: LatestResponse(latestAvailable: true, sessionId: "test"))
    }

    func reset(at baseURL: URL) async throws {}

    func downloadLatest(from baseURL: URL, to partURL: URL, role: CameraRole) async throws -> Int64 {
        let data = Data(repeating: 0, count: 100_001)
        try data.write(to: partURL)
        return Int64(data.count)
    }
}
