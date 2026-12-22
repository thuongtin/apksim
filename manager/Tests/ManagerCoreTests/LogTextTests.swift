@testable import ManagerCore
import Testing

@Suite struct LogTextTests {
    @Test func leavesOutTheManagersOwnQuestions() {
        let log = "[apksim] first-frame 431 ms\n[apksim] control 13:18:23 stats\r\nE app: stats\n[apksim] control 13:18:26 quit\n"
        #expect(LogText.end(of: log, most: 1000) == "[apksim] first-frame 431 ms\nE app: stats\n[apksim] control 13:18:26 quit")
    }

    @Test func keepsTheEndFromAWholeLineOn() {
        #expect(LogText.end(of: "first\nsecond\nthird", most: 14) == "second\nthird")
        #expect(LogText.end(of: "", most: 14) == "")
        #expect(LogText.end(of: "first\n" + String(repeating: "x", count: 20) + "end", most: 5) == "xxend")
    }
}
