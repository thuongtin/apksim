import ManagerCore
import Testing

struct PushTests {
    private func row(_ to: String?) -> PushOutcome { PushOutcome(file: "a", ok: to != nil, to: to) }

    @Test func allOfThemNameTheFolderOnlyWhenItIsOne() {
        #expect(PushState([row("/sdcard/Movies/a.mp4")]) == .done("Đã chép 1 tệp vào Movies"))
        #expect(PushState([row("/sdcard/Movies/a.mp4"), row("/sdcard/Pictures/b.jpg")]) == .done("Đã chép 2 tệp"))
    }

    @Test func someOrNoneIsAFailure() {
        #expect(PushState([row("/sdcard/Movies/a.mp4"), row(nil)]) == .failed("Chỉ chép được 1/2 tệp"))
        #expect(PushState([row(nil)]) == .failed("Không chép được"))
        #expect(PushState([]) == .failed("Không chép được"))
    }
}
