import Foundation
import Testing
@testable import ManagerCore

struct QuestionTests {
    /// An Android emulator, closed or open, with a backup made at that second.
    private func emulator(_ id: String, _ state: String = "stopped", backup: Int? = nil) throws -> Instance {
        let text = RowsTests.emulator(state, backup: backup.map(String.init) ?? "null").replacingOccurrences(of: "i6e93b9331c", with: id)
        return Instance(try JSONDecoder().decode(Row.self, from: Data(text.utf8)))
    }

    @Test func oneThatStopsWhileTheBoxIsOpenIsNotDeleted() throws {
        let asked = Question.delete(["a", "b"], in: [try emulator("a"), try emulator("b", "running", backup: 5), try emulator("c")])
        #expect((asked.going.map(\.id), asked.left, asked.backups.count) == (["a"], 1, 0))
        #expect(asked.toDelete(in: [try emulator("a"), try emulator("b", backup: 5), try emulator("c")]) == ["a"])
        // Nor is one that was opened meanwhile, or is gone.
        #expect(asked.toDelete(in: [try emulator("a", "running"), try emulator("b")]) == [])
        #expect(asked.toDelete(in: []) == [])
    }

    @Test func oneThatStopsWhileTheBoxIsOpenKeepsItsBackup() throws {
        let asked = Question.backUp(["a", "b", "n"], in: [try emulator("a", backup: 1), try emulator("b", "stopping", backup: 2), try emulator("n")])
        #expect((asked.going.map(\.id), asked.left, asked.backups.map(\.id)) == (["a", "n"], 1, ["a"]))
        #expect(asked.toBackUp(in: [try emulator("a", backup: 1), try emulator("b", backup: 2), try emulator("n")]) == ["a", "n"])
        #expect(asked.toBackUp(in: [try emulator("a", "running", backup: 1), try emulator("b", backup: 2), try emulator("n")]) == ["n"])
    }

    @Test func aBackupTheBoxDidNotNameIsNotReplaced() throws {
        let asked = Question.backUp(["a", "n"], in: [try emulator("a", backup: 1), try emulator("n")])
        #expect(asked.toBackUp(in: [try emulator("a", backup: 1), try emulator("n", backup: 9)]) == ["a"])
        #expect(asked.toBackUp(in: [try emulator("a", backup: 8), try emulator("n")]) == ["n"])
        #expect(asked.toBackUp(in: [try emulator("a"), try emulator("n")]) == ["a", "n"])
    }

    @Test func aBackupTheBoxDidNotNameIsNotDeleted() throws {
        let asked = Question.delete(["a", "n"], in: [try emulator("a", backup: 1), try emulator("n")])
        #expect(asked.toDelete(in: [try emulator("a", backup: 1), try emulator("n")]) == ["a", "n"])
        #expect(asked.toDelete(in: [try emulator("a", backup: 1), try emulator("n", backup: 9)]) == ["a"])
        #expect(asked.toDelete(in: [try emulator("a", backup: 8), try emulator("n")]) == ["n"])
        // One that is gone by now is no loss.
        #expect(asked.toDelete(in: [try emulator("a"), try emulator("n")]) == ["a", "n"])
    }

    @Test func theWordsFitTheKindOfInstance() throws {
        let android = try emulator("a", backup: 1)
        var own = android
        (own.id, own.isEmulator) = ("b", false)
        #expect((Instance.noun([android]), Instance.noun([android, own]), Instance.noun([own])) == ("máy ảo Android", "instance", "instance"))
        #expect(Question.restore("a", in: [android]).restoreLoses == "Mọi thứ trong máy ảo này sau lần sao lưu")
        #expect(Question.restore("b", in: [own]).restoreLoses == "Dữ liệu app trong instance này sau lần sao lưu")
    }

    @Test func oneThatGetsStuckWhileTheBoxIsOpenIsNotForced() throws {
        let all = [try emulator("a", "running"), try emulator("b", "running"), try emulator("c", "running")]
        let asked = Question.force(["a": "no answer", "b": "busy"], in: all)
        #expect(asked.going.map(\.id) == ["a", "b"])
        #expect(asked.toForce(["a": "no answer", "b": "busy", "c": "late"]) == ["a", "b"])
        // Nor is one that has stopped by itself since.
        #expect(asked.toForce(["b": "busy", "c": "late"]) == ["b"])
        #expect(asked.toForce(["c": "late"]) == [])
    }

    private let didNotQuit = "is still open: its app did not quit (--force ends its process)"

    private func named(_ id: String, _ name: String) throws -> Instance {
        var i = try emulator(id, "running")
        i.name = name
        return i
    }

    private func why(_ stuck: [String: String], _ all: [Instance]) -> String { Question.force(stuck, in: all).why }

    @Test func itSaysWhyInVietnameseWithoutTheId() throws {
        let one = [try named("i1", "Quay 001")]
        #expect(why(["i1": "i1 \(didNotQuit)"], one) == "App không tự thoát")
        #expect(why(["i1": "i1 is still open: its process did not end"], one) == "Đã buộc dừng nhưng tiến trình chưa kết thúc")
        #expect(why(["i1": "i1 is being backed up or restored: wait for that"], one) == "Đang sao lưu hoặc khôi phục, hãy chờ xong")
    }

    @Test func aReasonItDoesNotKnowIsShown() throws {
        let all = [try named("i1", "Quay 001"), try named("i2", "Quay 002")]
        #expect(why(["i1": "i1: [Errno 62] Too many levels: '/x/i1/pid'"], all) == "[Errno 62] Too many levels: '/x/i1/pid'")
        #expect(why(["i1": " \n"], all) == "Không rõ lý do")
        #expect(why(["i1": "i1 \(didNotQuit)", "i2": "no answer"], all) == "Quay 001: App không tự thoát\nQuay 002: no answer")
    }

    @Test func everyOneIsNamedUntilThereAreMany() throws {
        let all = try (1...8).map { try named("i\($0)", "Quay \($0)") }
        func same(_ n: Int) -> [String: String] { Dictionary(uniqueKeysWithValues: all.prefix(n).map { ($0.id, "\($0.id) \(didNotQuit)") }) }
        #expect(why(same(2), all) == "Quay 1, Quay 2: App không tự thoát")
        #expect(why(same(5), all) == "Quay 1, Quay 2, Quay 3, Quay 4, Quay 5: App không tự thoát")
        #expect(why(same(8), all) == "Quay 1, Quay 2, Quay 3, Quay 4, Quay 5 và 3 instance khác: App không tự thoát")
        let lines = why(Dictionary(uniqueKeysWithValues: all.map { ($0.id, "error \($0.id.dropFirst())") }), all).split(separator: "\n")
        #expect((lines.count, lines.first, lines.last) == (6, "Quay 1: error 1", "và 3 instance khác, vì lý do khác"))
    }

    @Test func theSameErrorWithEachOnesPathIsOneReason() throws {
        let all = try (1...8).map { try named("i000\($0)", "Quay \($0)") }
        func full(_ n: Int) -> [String: String] {
            Dictionary(uniqueKeysWithValues: all.prefix(n).map { ($0.id, "\($0.id): [Errno 28] No space left on device: '/x/\($0.id)/stopping'") })
        }
        let first = "Hết chỗ trên ổ đĩa: '/x/i0001/stopping'"
        #expect(why(full(1), all) == first)
        #expect(why(full(8), all) == "Quay 1, Quay 2, Quay 3, Quay 4, Quay 5 và 3 instance khác: \(first) (lỗi của Quay 1, các instance kia tương tự)")
        // What is copied has each one's own path and name, also past the five the box names.
        let copied = Question.force(full(8), in: all).whole.split(separator: "\n").map(String.init)
        #expect(copied == (1...8).map { "Quay \($0): Hết chỗ trên ổ đĩa: '/x/i000\($0)/stopping'" })
        #expect(Question.force(full(1), in: all).whole == first)
        // Another error stays a reason of its own, and one without a path is everybody's as it is.
        let mixed = full(2).merging(["i0003": "i0003: [Errno 5] Input/output error", "i0004": "i0004: [Errno 5] Input/output error"]) { $1 }
        #expect(why(mixed, all) == "Quay 1, Quay 2: \(first) (lỗi của Quay 1, các instance kia tương tự)\nQuay 3, Quay 4: [Errno 5] Input/output error")
    }

    @Test func thoseWithOneNameAreToldApart() throws {
        let all = [try named("i6e93b9331c", "Quay"), try named("i0000004444", "Quay"), try named("i0000014444", "Quay"), try named("i5", "Khác")]
        #expect(Question.force(["i5": ""], in: all).title == "Khác chưa dừng")
        // Also from one that did stop.
        #expect(Question.force(["i6e93b9331c": ""], in: all).title == "Quay (id ...331c) chưa dừng")
        let two = Question.force(["i6e93b9331c": "busy", "i0000004444": "busy"], in: all)
        #expect((two.title, two.why) == ("2 instance chưa dừng", "Quay (id ...331c), Quay (id ...04444): busy"))
    }

    @Test func everyBoxTellsThoseWithOneNameApart() throws {
        var all = [try emulator("i6e93b9331c", backup: 5), try emulator("i00000022bb", backup: 6), try emulator("i00000033cc")]
        for n in 0..<2 { all[n].name = "Quay" }
        all[2].name = "Khác"
        #expect(Question.delete(["i00000022bb"], in: all).title == "Xóa Quay (id ...22bb)?")
        #expect(Question.backUp(["i00000022bb"], in: all).title == "Thay bản sao lưu của Quay (id ...22bb)?")
        #expect(Question.restore("i00000022bb", in: all).title == "Khôi phục Quay (id ...22bb) từ bản sao lưu?")
        #expect(Question.delete(["i00000033cc"], in: all).title == "Xóa Khác?")
        // Many are counted by the title and named below it.
        let two = Question.delete(["i6e93b9331c", "i00000022bb"], in: all)
        #expect((two.title, two.names) == ("Xóa 2 instance?", "Quay (id ...22bb), Quay (id ...331c)"))
        #expect(Question.backUp(["i6e93b9331c", "i00000022bb"], in: all).title == "Thay 2 bản sao lưu?")
        #expect(two.name(all[0]) == "Quay (id ...331c)")
    }

    @Test func aLongListIsCutShort() throws {
        let all = try (1...8).map { var i = try emulator("i\($0)"); i.name = "Quay \($0)"; return i }
        #expect(Question.delete(Set(all.map(\.id)), in: all).names == "Quay 1, Quay 2, Quay 3, Quay 4, Quay 5 và 3 instance khác")
    }

    @Test func hundredsWithOneNameAreToldApartAtOnce() throws {
        let all = try (0..<1000).map { var i = try emulator(String(format: "i%010x", $0)); i.name = "Quay"; return i }
        let clock = ContinuousClock(), start = clock.now
        let question = Question.delete(Set(all.map(\.id)), in: all)
        #expect(question.names.hasSuffix(" và 995 instance khác"))
        #expect(Set(all.map(question.name)).count == 1000)
        #expect(clock.now - start < .seconds(3))
    }

    @Test func anotherBackupThanTheBoxSaidIsNotRestored() throws {
        let asked = Question.restore("a", in: [try emulator("a", backup: 1), try emulator("b", backup: 1)])
        #expect(asked.going.map(\.id) == ["a"])
        #expect(asked.toRestore(in: [try emulator("a", backup: 1), try emulator("b", backup: 1)]) == ["a"])
        #expect(asked.toRestore(in: [try emulator("a", backup: 9)]) == [])
        #expect(asked.toRestore(in: [try emulator("a", "running", backup: 1)]) == [])
        #expect(asked.toRestore(in: [try emulator("b", backup: 1)]) == [])
        #expect(Question.restore("a", in: [try emulator("a")]).going.isEmpty)
    }

    @Test func whatFailedIsNamedWithWhy() throws {
        let all = [try named("i1", "Quay"), try named("i2", "Quay"), try named("i3", "Khác")]
        let one = Failure("Không xóa được", ["i1": "i1 is open: stop it first"], of: 1, in: all)
        #expect((one.title, one.why) == ("Không xóa được Quay (id ...i1)", "Đang mở, hãy dừng trước"))
        let some = Failure("Không xóa được", ["i1": "i1 is open: stop it first", "i3": "i3: not all deleted: boom"], of: 3, in: all)
        #expect((some.title, some.why) == ("Không xóa được 2 trong 3 instance", "Khác: Chưa xóa hết: boom\nQuay (id ...i1): Đang mở, hãy dừng trước"))
        // The whole command failed: all have the one reason.
        let every = Failure("Không xóa được", ["i1": "boom", "i2": "boom", "i3": "boom"], of: 3, in: all)
        #expect((every.title, every.why) == ("Không xóa được 3 instance", "Khác, Quay (id ...i1), Quay (id ...i2): boom"))
        // One that is gone by now has only its id left.
        #expect(Failure("Không lưu được", ["i9": "no instance i9"], of: 1, in: all).title == "Không lưu được i9")
    }

    /// What the box's button did, and what it said of the others.
    private func confirmed(_ asked: Question, _ left: ([Instance]) -> Set<String>, _ failed: String, _ now: [Instance])
        -> (ran: [Set<String>], told: [String]) {
        var ran: [Set<String>] = [], told: [String] = []
        asked.confirm(left(now), in: now, failed) { ran.append($0) } tell: { told.append("\($0.title)\n\($0.why)") }
        return (ran, told)
    }

    private func called(_ name: String, _ i: Instance, _ change: (inout Instance) -> Void = { _ in }) -> Instance {
        var i = i
        i.name = name
        change(&i)
        return i
    }

    @Test func thoseLeftAloneAreNamedWithWhy() throws {
        let asked = Question.delete(["a", "b", "c", "d", "e", "f"], in: try ["a", "b", "c", "d", "e", "f"].map { called("Quay \($0)", try emulator($0)) })
        let now = [called("Quay a", try emulator("a")), called("Quay b", try emulator("b", "running")), called("Quay c", try emulator("c", backup: 9)),
                   called("Quay d", try emulator("d")) { $0.stage = .backup }, called("Quay e", try emulator("e")) { $0.broken = true }]
        let some = confirmed(asked, asked.toDelete, "Không xóa được", now)
        #expect(some.ran == [["a"]])
        #expect(some.told == ["""
            Không xóa được 5 trong 6 instance
            Quay b: Vừa được mở, hãy dừng trước
            Quay c: Vừa có bản sao lưu mới, hãy thử lại nếu vẫn muốn
            Quay d: Đang sao lưu hoặc khôi phục, hãy chờ xong
            Quay e: Giờ không đọc được instance này
            Quay f: Không còn trong danh sách
            """])
        // Nothing is said when all are as they were, and nothing is done when none is.
        let same = confirmed(asked, asked.toDelete, "Không xóa được", asked.going)
        #expect((same.ran, same.told) == ([["a", "b", "c", "d", "e", "f"]], []))
        let none = confirmed(asked, asked.toDelete, "Không xóa được", [])
        #expect((none.ran, none.told.count) == ([], 1))
    }

    @Test func eachBoxNamesTheOneItLeavesAlone() throws {
        let all = [called("Quay", try emulator("i00000011aa", backup: 1)), called("Quay", try emulator("i00000022bb", backup: 1))]
        // The name is the one the box used, also when the other one is gone by now.
        let another = [called("Quay", try emulator("i00000022bb", backup: 9))]
        let saving = Question.backUp(["i00000022bb"], in: all), restoring = Question.restore("i00000022bb", in: all)
        #expect(confirmed(saving, saving.toBackUp, "Không sao lưu được", another).told
            == ["Không sao lưu được Quay (id ...22bb)\nVừa có bản sao lưu mới, hãy thử lại nếu vẫn muốn"])
        #expect(confirmed(restoring, restoring.toRestore, "Không khôi phục được", another).told
            == ["Không khôi phục được Quay (id ...22bb)\nVừa có bản sao lưu mới, hãy thử lại nếu vẫn muốn"])
        #expect(confirmed(restoring, restoring.toRestore, "Không khôi phục được", [called("Quay", try emulator("i00000022bb"))]).told
            == ["Không khôi phục được Quay (id ...22bb)\nKhông còn bản sao lưu"])
    }

    @Test func thoseThatStoppedByThemselvesAreNamed() throws {
        let all = try ["a", "b", "c"].map { called("Quay \($0)", try emulator($0, "running")) }
        let asked = Question.force(["a": "busy", "b": "busy", "c": "busy"], in: all)
        #expect(asked.notForced(["a", "b", "c"], in: all) == "")
        #expect(asked.notForced(["a"], in: [all[0], called("Quay b", try emulator("b"))]) == "Đã tự dừng: Quay b, Quay c")
        // Asked to stop once more meanwhile.
        #expect(asked.notForced([], in: [called("Quay a", try emulator("a")), all[1]]) == "Đã tự dừng: Quay a, Quay c. Đang dừng: Quay b")
    }
}
