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
        #expect(why(["i1": "i1: [Errno 13] Permission denied: '/x/i1/pid'"], all) == "[Errno 13] Permission denied: '/x/Quay 001/pid'")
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

    @Test func itSaysWhenNothingIsLeftToDo() throws {
        let asked = Question.delete(["a", "b"], in: [try emulator("a"), try emulator("b")])
        var ran: [Set<String>] = [], said: [String] = []
        asked.confirm(asked.toDelete(in: [try emulator("a", "running")]), { ran.append($0) }, say: { said.append($0) })
        #expect((ran, said) == ([], ["Không làm gì: 2 instance đã thay đổi trong lúc hỏi"]))
        asked.confirm(asked.toDelete(in: [try emulator("a")]), { ran.append($0) }, say: { said.append($0) })
        #expect((ran, said.count) == ([["a"]], 1))
    }
}
