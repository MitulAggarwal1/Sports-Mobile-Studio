import XCTest
@testable import GolfCam_iOS

final class SubnetTests: XCTestCase {
    func testTwentyFourEnumerationExcludesNetworkBroadcastAndPhone() {
        let subnet = ActiveSubnet(address: 0xC0A8_0115, prefixLength: 24)
        let candidates = subnet.candidates(maximum: 300)
        XCTAssertEqual(subnet.addressString, "192.168.1.21")
        XCTAssertEqual(subnet.cidr, "192.168.1.0/24")
        XCTAssertEqual(candidates.count, 253)
        XCTAssertFalse(candidates.contains("192.168.1.0"))
        XCTAssertFalse(candidates.contains("192.168.1.21"))
        XCTAssertFalse(candidates.contains("192.168.1.255"))
        XCTAssertTrue(candidates.contains("192.168.1.22"))
    }

    func testLargeSubnetIsBoundedAroundPhone() {
        let subnet = ActiveSubnet(address: 0x0A01_7764, prefixLength: 16)
        let candidates = subnet.candidates(maximum: 128)
        XCTAssertEqual(candidates.count, 127)
        XCTAssertTrue(candidates.contains("10.1.119.99"))
    }
}
