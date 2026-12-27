import Testing
@testable import ManagerCore

@Suite struct NoticeTests {
    @Test func errorsComeFirstAndStay() {
        var all = Notices()
        let news = all.add(.done, "a"), error = all.add(.error, "b"), work = all.add(.busy, "c"), offer = all.add(.done, "d", action: .undo)
        #expect(all.shown.map(\.title) == ["b", "a", "c", "d"])
        #expect([news, error, work, offer].map { all[$0]!.lasts } == [5, nil, nil, 10])
        all.close(error)
        #expect(all.shown.map(\.title) == ["a", "c", "d"] && all[error] == nil)
    }

    @Test func onlyNewsMakesRoom() {
        var all = Notices()
        for n in 0..<Notices.most { _ = all.add(n == 0 ? .error : n == 1 ? .busy : .done, "\(n)") }
        _ = all.add(.done, "4")
        #expect(all.shown.map(\.title) == ["0", "1", "3", "4"])
        for n in 5..<8 { _ = all.add(.error, "\(n)") }
        #expect(all.shown.map(\.title) == ["0", "5", "6", "7", "1"])
        // Errors alone are never thrown away, and what is new is shown.
        _ = all.add(.done, "8")
        #expect(all.shown.count == 6 && all.shown.last?.title == "8")
    }

    @Test func theSameErrorAgainIsSaidOnce() {
        var all = Notices()
        let first = all.add(.error, "a", detail: "x"), again = all.add(.error, "a", detail: "x")
        _ = all.add(.error, "a", detail: "y")
        #expect(all.shown.count == 2 && all[first] == nil && all[again] != nil)
    }

    @Test func onlyWorkThatGoesOnCannotBeClosed() {
        var all = Notices()
        _ = all.add(.busy, "a")
        #expect(!all.canClose)
        _ = all.add(.done, "b")
        #expect(all.canClose)
    }
}

@Suite struct BreakdownTests {
    /// `#expect` does not take a call that changes a value.
    private final class Watch {
        private var seen = Breakdowns()

        func see(_ all: [Instance]) -> Bool { seen.see(all) }
        func notice(in all: [Instance], shortNames: [String: String] = [:]) -> (title: String, detail: String?, action: Notice.Action)? {
            seen.notice(in: all, shortNames: shortNames)
        }
        func clear() { seen.clear() }
    }

    private func all(_ states: RunState...) -> [Instance] {
        zip(["1", "2", "3"], states).map { Fixture.one($0, "Máy \($0)", "a", "phone", nil, nil, [], $1) }
    }

    @Test func oneThatWasBrokenBeforeIsNotNews() {
        let seen = Watch()
        #expect(!seen.see(all(.failed, .stopped)) && !seen.see(all(.failed, .stopped)))
        #expect(seen.notice(in: all(.failed, .stopped)) == nil)
    }

    @Test func oneIsToldByNameWithItsLog() throws {
        let seen = Watch()
        _ = seen.see(all(.queued, .running))
        #expect(!seen.see(all(.starting, .running)))
        let now = all(.failed, .running)
        #expect(seen.see(now) && !seen.see(now))
        let notice = try #require(seen.notice(in: now))
        #expect(notice.title == "Không mở được Máy 1" && notice.detail == now[0].fault?.title && notice.action == .log("1"))
        // It is opened again: there is nothing to tell any more.
        #expect(seen.see(all(.starting, .running)) && seen.notice(in: all(.starting, .running)) == nil)
    }

    /// Its Android runs on, so its state alone does not say it.
    @Test func anEmulatorWithoutItsAppIsNews() throws {
        func android(_ state: RunState, _ stage: Stage?, _ fault: Fault? = nil) -> [Instance] {
            var one = all(state)[0]
            (one.isEmulator, one.stage, one.fault) = (true, stage, fault)
            return [one]
        }
        let seen = Watch()
        _ = seen.see(android(.starting, .installing))
        let refused = android(.running, .refused, .notInstalled("no room"))
        #expect(seen.see(refused) && !seen.see(refused))
        let notice = try #require(seen.notice(in: refused))
        #expect(notice.title == "Không mở được Máy 1" && notice.detail == refused[0].fault?.title && notice.action == .log("1"))
        // Closing it is nothing to tell, nor is one that opens at last.
        #expect(seen.see(android(.stopped, nil)) && seen.notice(in: android(.stopped, nil)) == nil)
        #expect(!seen.see(android(.starting, .starting)) && !seen.see(android(.running, nil)))
        _ = seen.see(android(.starting, .starting))
        let unopened = android(.running, .unopened)
        #expect(seen.see(unopened) && seen.notice(in: unopened)?.detail == Stage.unopened.title)
        #expect(!Watch().see(refused))
    }

    /// Then it ends by itself.
    @Test(arguments: [Stage.unopened, .refused]) func anEmulatorWithoutItsAppThatEndsIsNewsAgain(stage: Stage) throws {
        func android(_ state: RunState, _ stage: Stage? = nil) -> [Instance] {
            var one = all(state)[0]
            (one.isEmulator, one.stage) = (true, stage)
            return [one]
        }
        for isRead in [true, false] {
            let seen = Watch()
            _ = seen.see(android(.starting, .installing))
            #expect(seen.see(android(.running, stage)))
            if isRead { seen.clear() }
            #expect(seen.see(android(.failed)) && !seen.see(android(.failed)))
            #expect(seen.notice(in: android(.failed))?.title == "Máy 1 đã dừng")
        }
        // Not when somebody closes it.
        let seen = Watch()
        _ = seen.see(android(.running, stage))
        #expect(!seen.see(android(.stopping)) && !seen.see(android(.failed)))
    }

    @Test func oneThatLostItsAPKAsksForIt() throws {
        let seen = Watch()
        _ = seen.see(all(.stopped))
        var now = all(.failed)
        (now[0].kept, now[0].fault) = (false, Fault(code: "no-apk", why: "1: its APK is gone: /a.apk"))
        #expect(seen.see(now))
        let notice = try #require(seen.notice(in: now))
        #expect(notice.title == "Máy 1 cần chọn lại APK" && notice.detail == now[0].fault?.title && notice.action == .apk("1"))
        #expect(seen.notice(in: now, shortNames: ["1": "Máy"])?.title == "Máy cần chọn lại APK")
    }

    @Test func oneTakenOutOfTheQueueIsNotNews() {
        let seen = Watch()
        _ = seen.see(all(.failed))
        #expect(!seen.see(all(.queued)) && !seen.see(all(.failed)))
    }

    @Test func severalAreToldTogetherUntilSomebodyLooks() throws {
        let seen = Watch()
        _ = seen.see(all(.running, .starting, .running))
        #expect(seen.see(all(.failed, .starting, .running)))
        #expect(seen.notice(in: all(.failed, .starting, .running))?.title == "Máy 1 đã dừng")
        let now = all(.failed, .failed, .running)
        #expect(seen.see(now))
        let notice = try #require(seen.notice(in: now))
        #expect(notice.title == "2 instance gặp lỗi" && notice.action == .failed)
        seen.clear()
        #expect(seen.see(all(.failed, .failed, .failed)))
        #expect(seen.notice(in: all(.failed, .failed, .failed))?.title == "Máy 3 đã dừng")
    }

    @Test func oneThatIsStoppedOrDeletedIsNotNews() {
        let seen = Watch()
        _ = seen.see(all(.stopping, .running))
        #expect(!seen.see(all(.failed, .running)))
        #expect(seen.see(all(.failed, .failed)))
        #expect(seen.see(all(.failed)) && seen.notice(in: all(.failed)) == nil)
    }
}

@Suite struct LabelChangeTests {
    private let before = ["1": Labels(name: "a", category: "x", tags: ["t"]), "2": Labels(name: "b"), "3": Labels(name: "c", category: "y")]

    private func moved() -> LabelChange { LabelChange(from: before, to: before.mapValues { var l = $0; l.category = "y"; return l }) }

    @Test func eachGetsBackWhatItHad() {
        let change = moved()
        #expect(change.ids == ["1", "2"])  // the third was there already
        let after = before.merging(change.made(in: before)) { $1 }
        #expect(after.values.allSatisfy { $0.category == "y" })
        #expect(after.merging(change.reversed.made(in: after)) { $1 } == before)
    }

    @Test func whatElseWasChangedSinceStays() {
        let change = moved()
        var now = before.merging(change.made(in: before)) { $1 }
        now["1"]!.tags = ["t", "u"]
        now["2"] = nil
        #expect(change.reversed.made(in: now) == ["1": Labels(name: "a", category: "x", tags: ["t", "u"])])
    }

    @Test func aNewerValueOfTheSameThingStays() {
        let change = moved()
        var now = before.merging(change.made(in: before)) { $1 }
        now["1"]!.category = "z"
        let back = change.reversed
        #expect(back.made(in: now) == ["1": now["1"]!, "2": before["2"]!])
        // Told apart from one that has what it had already.
        #expect(!back.isMade("1", in: now["1"]!) && !back.isMade("2", in: now["2"]!) && back.isMade("1", in: before["1"]!))
    }

    @Test func onlyTheSameThingOfTheSameInstanceMeets() {
        func change(_ id: String, _ edit: (inout Labels) -> Void) -> LabelChange {
            var after = before
            edit(&after[id]!)
            return LabelChange(from: before, to: after)
        }
        #expect(moved().meets(change("1") { $0.category = nil }))
        #expect(!moved().meets(change("1") { $0.note = "n" }))
        #expect(!moved().meets(change("3") { $0.category = nil }))
        #expect(LabelChange(from: before, to: before).isEmpty)
    }
}
