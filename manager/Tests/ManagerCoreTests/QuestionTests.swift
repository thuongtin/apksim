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
}
