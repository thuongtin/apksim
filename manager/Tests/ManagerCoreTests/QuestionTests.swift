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

    @Test func itSaysWhenNothingIsLeftToDo() throws {
        let asked = Question.delete(["a", "b"], in: [try emulator("a"), try emulator("b")])
        var ran: [Set<String>] = [], said: [String] = []
        asked.confirm(asked.toDelete(in: [try emulator("a", "running")]), { ran.append($0) }, say: { said.append($0) })
        #expect((ran, said) == ([], ["Không làm gì: 2 instance đã thay đổi trong lúc hỏi"]))
        asked.confirm(asked.toDelete(in: [try emulator("a")]), { ran.append($0) }, say: { said.append($0) })
        #expect((ran, said.count) == ([["a"]], 1))
    }
}
