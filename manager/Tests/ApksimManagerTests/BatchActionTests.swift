import Foundation
import ManagerCore
import Testing
@testable import ApksimManager

/// What can be done to instances in each state, and which of it stands first.
@Suite struct BatchActionTests {
    /// Android emulators, which are what backups are for.
    private func instance(_ id: String, _ state: String, exit: String = "null", backup: String = "null") throws -> Instance {
        Instance(try JSONDecoder().decode(Row.self, from: Data("""
            {"id": "\(id)", "slot": "\(id)", "name": "\(id)", "tags": [], "note": "", "kind": "emulator", "backup": \(backup),
             "app": {"apk": "/a.apk", "package": "dev.example.app"}, "device": "medium_phone", "identity": {}, "created": 1,
             "exit": \(exit), "state": "\(state)", "data": "", "log": ""}
            """.utf8)))
    }

    private func actions(_ list: [Instance]) -> Set<BatchAction> { Set(BatchAction.allCases.filter { $0.applies(to: list) }) }

    @Test func whatAppliesFollowsTheState() throws {
        let closed = try instance("a", "stopped"), saved = try instance("b", "stopped", backup: "5"), open = try instance("c", "running")
        #expect(actions([]).isEmpty)
        #expect(actions([closed]) == [.start, .startHidden, .log, .category, .tag, .snapshot, .delete])
        #expect(actions([saved]).subtracting(actions([closed])) == [.restore])
        #expect(actions([open]) == [.stop, .window, .log, .category, .tag])
        // With several, each takes those it can do something to, and what is for one alone is not there.
        #expect(actions([closed, saved, open]) == [.start, .startHidden, .stop, .category, .tag, .snapshot, .delete])
        #expect(BatchAction.stop.takes([closed, saved, open]).map(\.id) == ["c"])
        #expect(BatchAction.start.note(for: [closed, saved, open]) == "2 trên 3")
        #expect(BatchAction.log.note(for: [closed, open]) == "Chỉ cho một instance")
    }

    @Test func theFirstTwoCanBeDone() throws {
        let failed = try instance("d", "failed", exit: #"{"code": 1}"#)
        #expect(failed.state == .failed && BatchAction.first(for: failed) == [.start, .log])
        #expect(BatchAction.start.title(for: [failed]) == "Mở lại")
        for i in [failed, try instance("a", "stopped"), try instance("c", "running")] {
            #expect(BatchAction.first(for: i).allSatisfy { $0.applies(to: [i]) }, "\(i.id)")
        }
    }

    /// Its Android is on without the app: marked as what needs somebody, and it can still be stopped.
    @Test(arguments: [Stage.unopened, .refused]) func oneOpenWithoutItsAppIsMarkedAndStops(_ stage: Stage) throws {
        var i = try instance("e", "running")
        #expect(i.mark == .running)
        i.stage = stage
        #expect(i.didNotOpen && i.mark == .failed && i.state == .running)
        #expect(BatchAction.stop.applies(to: [i]) && BatchAction.first(for: i).contains(.stop) && !BatchAction.start.applies(to: [i]))
        let context = ScopeContext([i])
        #expect(Scope.failed.contains(i, context) && Scope.running.contains(i, context))
        // Once it is being stopped nobody has to do more.
        i.state = .stopping
        #expect(!i.didNotOpen && i.mark == .stopping)
    }

    @Test func aClosedOneGetsAnotherAPK() throws {
        var closed = try instance("a", "stopped"), open = try instance("c", "running")
        #expect(!BatchAction.apk.applies(to: [closed]))  // an apksim that keeps no copies has no command for it
        (closed.kept, open.kept) = (true, true)
        #expect(BatchAction.apk.applies(to: [closed]) && !BatchAction.apk.applies(to: [open]))
        #expect(!BatchAction.apk.applies(to: [closed, closed]) && BatchAction.apk.note(for: [closed, open]) == "Chỉ cho một instance")
        #expect(BatchAction.apk.title(for: [closed]) == "Đổi file APK")
        (closed.state, closed.fault) = (.failed, Fault(code: "no-apk", why: "x"))
        #expect(BatchAction.first(for: closed) == [.apk, .log] && BatchAction.apk.title(for: [closed]) == "Chọn lại APK")
    }

    /// The palette opens on the first of these, and Return does it.
    @Test func theFirstForAnOpenOneIsItsWindow() throws {
        let open = try instance("c", "running")
        #expect(BatchAction.allCases.first { $0.applies(to: [open]) } == .window)
    }
}
