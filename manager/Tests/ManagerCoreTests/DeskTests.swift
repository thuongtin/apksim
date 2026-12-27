import Foundation
import Testing
@testable import ManagerCore

struct DeskTests {
    private func instance(_ id: String, _ name: String, _ app: String = "a", state: RunState = .stopped) -> Instance {
        Instance(id: id, name: name, appID: app, deviceID: "phone", state: state)
    }

    @Test func screensAreWhatIsOnOrBrokenAndTheShelfIsByName() {
        let desk = Desk([instance("1", "Zed"), instance("2", "B", state: .running), instance("3", "A", state: .failed),
                         instance("4", "app 10"), instance("5", "app 2"), instance("6", "C", state: .queued)], name: \.name)
        #expect(desk.screens.map(\.id) == ["2", "3", "6"])
        #expect(desk.shelf.map(\.name) == ["app 2", "app 10", "Zed"])
    }

    @Test func arrowsGoThroughTheScreensAndTheShelf() {
        let desk = Desk([instance("s1", "1", state: .running), instance("s2", "2", state: .running)]
                        + ["a", "b", "c", "d", "e"].map { instance($0, $0) }, name: \.name)
        #expect(desk.next(from: "s1", .right, columns: 3) == "s2")
        #expect(desk.next(from: "s2", .right, columns: 3) == "s2")
        #expect(desk.next(from: "s2", .down, columns: 3) == "a")
        #expect(desk.next(from: "b", .down, columns: 3) == "e")
        #expect(desk.next(from: "c", .down, columns: 3) == "e")
        #expect(desk.next(from: "d", .down, columns: 3) == "d")
        #expect(desk.next(from: "d", .up, columns: 3) == "a")
        #expect(desk.next(from: "b", .up, columns: 3) == "s1")
        #expect(desk.next(from: "gone", .left, columns: 3) == "s1")
        #expect(Desk([], name: \.name).next(from: "a", .left, columns: 3) == nil)
    }

    @Test func theNumberIsLeftOutOnlyOfTheOneCopyTheFormNamed() {
        var app = AppInfo(id: "a", name: "Clipbox", apk: ""), other = AppInfo(id: "b", name: "Shop", apk: "")
        app.alias = "clipbox"
        other.alias = "shop"
        let apps = ["a": app, "b": other, "c": AppInfo(id: "c", name: "Agent", apk: "")]
        #expect(Desk.shortNames([instance("1", "Clipbox 001")], apps) == ["1": "Clipbox"])
        #expect(Desk.shortNames([instance("1", "clipbox 001")], apps) == ["1": "clipbox"])
        // Two of one app keep their numbers; a name somebody chose and a later number stay.
        #expect(Desk.shortNames([instance("1", "Clipbox 001"), instance("2", "Clipbox 002")], apps).isEmpty)
        #expect(Desk.shortNames([instance("1", "Việc 001"), instance("2", "Shop 002", "b")], apps).isEmpty)
    }

    @Test func aLaterClickDoesNothingOnlyAfterOneThatDid() {
        func repeats(_ count: Int, _ time: Double, _ actedAt: Double?) -> Bool {
            Desk.repeats(clickCount: count, at: time, actedAt: actedAt, interval: 0.5)
        }
        #expect(!repeats(1, 10, 9.9))
        #expect(repeats(2, 10.3, 10) && repeats(3, 10.6, 10))
        // The first click never arrived, or what did something was long before.
        #expect(!repeats(2, 10.3, nil))
        #expect(!repeats(2, 30, 10))
    }

    @Test func aSizeSaysItsShape() {
        for device in ["2560x1600", "2560x1600@1.5", "2560x1600px@240dpi"] {
            #expect(Desk.size(of: device).map { [$0.width, $0.height] } == [2560, 1600], "\(device)")
        }
        for other in ["phone", "galaxy-s25", "samsung/a16", "0x100", "10x", "1080x2400dpi", ""] {
            #expect(Desk.size(of: other) == nil, "\(other)")
        }
    }

    @Test func aDismissedFailureWaitsOnTheShelfUntilSomethingElseHappens() {
        var failed = instance("1", "A", state: .failed)
        (failed.fault, failed.lastOpened) = (Fault(exitCode: 137, reason: nil), Date(timeIntervalSince1970: 100))
        var dismissed = Dismissals()
        dismissed.dismiss(failed)
        var desk = Desk([failed], dismissed: dismissed, name: \.name)
        #expect(desk.screens.isEmpty && desk.shelf.map(\.mark) == [.failed])
        dismissed.forget([failed])
        #expect(dismissed.covers(failed))
        // A later run that ended alike while nothing watched.
        var later = failed
        later.lastOpened = Date(timeIntervalSince1970: 200)
        desk = Desk([later], dismissed: dismissed, name: \.name)
        #expect(desk.screens.map(\.id) == ["1"])
        // Opened again and refused, which reads the same as before: the start in between has let go of the first.
        var starting = failed
        (starting.state, starting.fault) = (.queued, nil)
        dismissed.forget([starting])
        #expect(!dismissed.covers(failed) && dismissed.marks.isEmpty)
    }

    @Test func onlyAClosedOneThatFailedCanBeDismissed() {
        var unopened = instance("1", "A", state: .running)
        unopened.stage = .unopened
        #expect(!Dismissals.offers(unopened))
        #expect(!Dismissals.offers(instance("2", "B")))
        #expect(Dismissals.offers(instance("3", "C", state: .failed)))
    }

    @Test func aScreenKeepsItsShapeInTheRoom() {
        let tall = Desk.screen(width: 1080, height: 2160, within: (560, 500))
        #expect(tall.width == 250 && tall.height == 500)
        let wide = Desk.screen(width: 1920, height: 1080, within: (480, 500))
        #expect(wide.width == 480 && wide.height == 270)
    }
}
