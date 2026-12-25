import Testing
@testable import ManagerCore

@Suite struct AddJobTests {
    private func job(_ apps: String..., opens: Bool = true) -> AddJob {
        var job = AddJob()
        job.add(apps, opens: opens)
        return job
    }

    private func one(_ id: String, _ state: RunState, _ stage: Stage? = nil) -> Instance {
        var one = Fixture.one(id, id, "a", "phone", nil, nil, [], state)
        one.stage = stage
        return one
    }

    @Test func anAppIsDoneWhenItsInstancesHaveOpened() {
        var job = job("a", "b"), states: [String: RunState] = ["1": .queued, "2": .starting]
        #expect(job.title == "Đang thêm 2 app" && job.done == 0)
        #expect(job.next() == 0)
        job.made(0, ["1", "2"])
        job.see { one($0, states[$0]!) }
        #expect(job.done == 0 && job.next() == 1)
        states = ["1": .running, "2": .starting]
        job.see { one($0, states[$0]!) }
        #expect(job.done == 0)
        states["2"] = .running
        job.see { one($0, states[$0]!) }
        #expect(job.done == 1 && !job.isOver)
        job.made(1, ["3"])
        states["3"] = .running
        // One that has opened stays done, whatever happens to it later.
        states["1"] = .starting
        job.see { one($0, states[$0]!) }
        #expect(job.done == 2 && job.isOver && job.isWhole && job.title == "Đã thêm 2 app" && job.next() == nil)
    }

    @Test func oneThatDidNotOpenIsNotWell() {
        var job = job("a", "b"), states: [String: RunState] = ["1": .running, "2": .queued]
        _ = job.next()
        job.made(0, ["1"])
        _ = job.next()
        job.made(1, ["2"])
        job.see { one($0, states[$0]!) }
        // Stopping what waits to open is about these only.
        #expect(job.opening == ["2"])
        states["2"] = .failed
        job.see { one($0, states[$0]!) }
        #expect(job.isOver && !job.isWhole && job.opening.isEmpty && job.title == "Đã thêm 2 app")
    }

    /// An Android emulator goes on running when it does not take the app, or the app ends as it opens.
    @Test func anEmulatorWithoutTheAppIsNotWell() {
        for stage in [Stage.refused, .unopened] {
            var job = job("a")
            _ = job.next()
            job.made(0, ["1", "2"])
            let all = [one("1", .running, stage), one("2", .running)]
            job.see { id in all.first { $0.id == id } }
            #expect(job.isOver && !job.isWhole && job.word(job.entries[0], all) { _ in "" } == "Đã mở 1 trên 2, 1 lỗi")
        }
    }

    @Test func oneThatIsNotToOpenIsDoneOnceMade() {
        var job = job("a", opens: false)
        _ = job.next()
        #expect(job.done == 0)
        job.made(0, ["1"])
        #expect(job.done == 1 && job.isWhole)
    }

    @Test func oneThatIsRefusedLeavesTheOthers() throws {
        var job = job("a", "b", "c", opens: false)
        while let n = job.next() { n == 1 ? job.failed(n, "hết chỗ") : job.made(n, ["\(n)"]) }
        #expect(job.isOver && !job.isWhole && job.done == 3 && job.title == "Đã thêm 2 trên 3 app")
        #expect(job.failure(from: 0) == Failure(title: "Không thêm được b", why: "hết chỗ"))
        #expect(job.failure(from: 2) == nil)
        job.add(["d", "e"], opens: false)
        while let n = job.next() { job.failed(n, "hỏng") }
        let failure = try #require(job.failure(from: 3))
        #expect(failure.title == "Không thêm được 2 trên 2 app" && failure.why == "d: hỏng\ne: hỏng")
    }

    @Test func cancellingStopsWhatHasNotBegun() {
        var job = job("a", "b", "c", "d")
        _ = job.next()
        job.made(0, ["1"])
        _ = job.next()
        job.cancel()
        #expect(job.entries.map(\.phase) == [.made(["1"]), .creating, .cancelled, .cancelled])
        #expect(!job.isOver && job.next() == nil && job.title == "Đang dừng thêm app")
        // apksim was at the second one: it is made, and does not open. The first one is taken out of the queue.
        #expect(!job.entries[1].opens)
        job.made(1, ["2"])
        job.see { one($0, .stopped) }
        #expect(job.isOver && !job.isWhole && job.done == 2 && job.title == "Đã thêm 2 trên 4 app")
        #expect(job.entries.map { job.word($0, [], { _ in "" }) } == ["Đã tạo", "Đã tạo", "Chưa thêm", "Chưa thêm"])
        #expect(job.failure(from: 0) == nil)
        // More can be added to it.
        job.add(["e"], opens: false)
        #expect(job.next() == 4 && !job.isCancelled)
    }

    @Test func nothingMadeSaysSo() {
        var job = job("a", "b")
        job.cancel()
        #expect(job.isOver && job.done == 0 && job.title == "Chưa thêm được app nào")
    }

    @Test func wordsAreWhatTheInstancesSay() {
        var job = job("a")
        func word(_ instances: Instance...) -> String { job.word(job.entries[0], instances) { "như danh sách: \($0.id)" } }
        #expect(word() == "Đang chờ")
        _ = job.next()
        #expect(word() == "Đang tạo")
        var several = job
        job.made(0, ["1"])
        #expect(word(one("1", .starting)) == "như danh sách: 1" && word(one("1", .failed)) == "như danh sách: 1")
        #expect(word(one("1", .running)) == "Đã mở" && word(one("1", .stopped)) == "Đã tạo, chưa mở" && word() == "Đã tạo")
        job.see { one($0, .running) }
        #expect(word(one("1", .stopped)) == "Đã dừng")
        var refused = one("1", .stopped)
        refused.blocked = true
        #expect(word(refused) == "như danh sách: 1")
        several.made(0, ["1", "2", "3"])
        several.see { one($0, $0 == "2" ? .running : .starting) }
        #expect(several.word(several.entries[0], [one("1", .running), one("2", .stopped), one("3", .stopped)]) { _ in "" } == "Đã mở 2 trên 3")
        #expect(several.word(several.entries[0], [one("1", .running), one("2", .failed), one("3", .queued)]) { _ in "" } == "Đã mở 1 trên 3, 1 lỗi")
    }

    /// apksim has the time that somebody asked for it, whether the app opened or not.
    @Test func oneThatClosedBeforeItsAppOpenedHasNotOpened() {
        var job = job("a", "b")
        while let n = job.next() { job.made(n, n == 0 ? ["1"] : ["2", "3"]) }
        func word(_ n: Int, _ instances: Instance...) -> String { job.word(job.entries[n], instances) { _ in "" } }
        var closed = one("1", .stopped)
        closed.lastOpened = .now
        job.see { one($0, .starting, .booting) }
        #expect(word(0, closed) == "Đã tạo, chưa mở")
        job.see { one($0, .running, $0 == "3" ? nil : .refused) }
        #expect(job.isOver && word(0, closed) == "Đã tạo, chưa mở")
        #expect(word(1, one("2", .stopped), one("3", .stopped)) == "Đã mở 1 trên 2")
        // Somebody opens it again after the others are done.
        job.see { one($0, .running) }
        #expect(word(0, closed) == "Đã dừng" && word(1, one("2", .stopped), one("3", .stopped)) == "Đã mở 2 trên 2")
    }
}
