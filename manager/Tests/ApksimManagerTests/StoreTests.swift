import Foundation
import ManagerCore
import Testing
@testable import ApksimManager

/// What the window says when apksim refuses something.
@MainActor @Suite struct StoreTests {
    /// Keeps nothing, and reads nothing of what the app has kept on this Mac.
    private final class NoSettings: UserDefaults {
        override func data(forKey key: String) -> Data? { nil }
        override func set(_ value: Any?, forKey key: String) {}
    }

    /// Closed Android emulators, all called "Quay". It answers for each what `refusals` says, nothing for those in
    /// `unsaid`, or fails as a whole.
    private final class Refusing: Backend {
        let apps: [AppInfo] = []
        var rows: [String: Row] = [:], refusals: [String: String] = [:], broken: String?, unsaid: Set<String> = []

        init(_ ids: [String]) throws {
            for id in ids {
                rows[id] = try JSONDecoder().decode(Row.self, from: Data("""
                    {"id": "\(id)", "slot": "\(id)", "name": "Quay", "tags": [], "note": "", "kind": "emulator", "backup": 5,
                     "app": {"apk": "/a.apk", "package": "dev.example.app"}, "device": "medium_phone", "identity": {},
                     "created": 1, "state": "stopped", "data": "", "log": ""}
                    """.utf8))
            }
        }

        private func answer(_ ids: [String]) throws -> [Outcome] {
            if let broken { throw Refused(why: broken) }
            return ids.filter { !unsaid.contains($0) }.map { Outcome(id: $0, ok: refusals[$0] == nil, error: refusals[$0]) }
        }

        func watch(_ hear: @escaping @MainActor (Heard) -> Void) { hear(.event(.snapshot(Array(rows.values)))) }
        func list(_ ids: [String]) async throws -> [Row] { ids.compactMap { rows[$0] } }
        func inspect(_ apks: [String]) async throws -> [AppFile] { [] }
        func create(_ new: [NewInstance]) async throws -> [Row] { throw Refused(why: broken ?? "") }
        func set(_ id: String, _ labels: Labels) async throws -> Row {
            if let why = broken ?? refusals[id] { throw Refused(why: why) }
            rows[id]!.details!.note = labels.note
            return rows[id]!
        }
        func start(_ ids: [String], hidden: Bool) async throws -> [Outcome] { try answer(ids) }
        func stop(_ ids: [String], force: Bool) async throws -> [Outcome] { try answer(ids) }
        func delete(_ ids: [String]) async throws -> [Outcome] {
            let outcomes = try answer(ids)
            for outcome in outcomes where outcome.ok { rows[outcome.id] = nil }
            return outcomes
        }
        func backup(_ ids: [String]) async throws -> [Outcome] { try answer(ids) }
        func restore(_ ids: [String]) async throws -> [Outcome] { try answer(ids) }
        func showWindow(port: Int) async throws {}
        func devices(_ arguments: [String]) async throws -> CommandOutput { throw DeviceSearchError.unsupported }
    }

    private let ids = ["i00000011aa", "i00000022bb", "i00000033cc"]

    private func store(_ backend: Refusing) -> Store { Store(backend, NoSettings()) }

    private func wait(_ done: () -> Bool) async throws {
        for _ in 0..<500 where !done() { try await Task.sleep(for: .milliseconds(10)) }
    }

    @Test func oneThatIsNotDeletedStaysAndIsNamed() async throws {
        let backend = try Refusing(ids)
        backend.refusals[ids[1]] = "\(ids[1]): not all deleted: [Errno 13] Permission denied: '/x'"
        let store = store(backend)
        store.delete(Set(ids))
        try await wait { !store.failures.isEmpty }
        #expect(store.library.instances.map(\.id) == [ids[1]])
        #expect(store.failures.map(\.title) == ["Không xóa được Quay (id ...22bb)"])
        #expect(store.failures.map(\.why) == ["Chưa xóa hết: Không có quyền truy cập: '/x'"])
        #expect(store.notice == "Đã xóa 2 instance")
        // The box takes it once.
        #expect(store.nextFailure()?.title == "Không xóa được Quay (id ...22bb)" && store.nextFailure() == nil)
    }

    @Test func oneThatApksimSaysNothingOfIsNotTakenForDeleted() async throws {
        let backend = try Refusing(ids)
        backend.unsaid = [ids[2]]
        let store = store(backend)
        store.delete(Set(ids))
        try await wait { !store.failures.isEmpty }
        #expect(store.library.instances.map(\.id) == [ids[2]])
        #expect(store.failures.map(\.title) == ["Không xóa được Quay (id ...33cc)"])
        #expect(store.failures.map(\.why) == ["Không rõ lý do"])
    }

    @Test func aCommandThatFailsAsAWholeIsSaidOnce() async throws {
        let backend = try Refusing(ids)
        backend.broken = "cannot save: [Errno 28] No space left on device"
        let store = store(backend)
        store.backUp(Set(ids))
        try await wait { !store.failures.isEmpty }
        #expect(store.failures.map(\.title) == ["Không sao lưu được 3 instance"])
        #expect(store.failures.map(\.why) == ["Quay (id ...11aa), Quay (id ...22bb), Quay (id ...33cc): Không lưu được: Hết chỗ trên ổ đĩa"])
        #expect(store.notice == "")
    }

    @Test func labelsThatAreNotSavedGoBackAndAreToldTogether() async throws {
        let backend = try Refusing(ids)
        for id in ids.dropFirst() { backend.refusals[id] = "\(id) is being backed up or restored: wait for that" }
        let store = store(backend)
        store.edit(Set(ids), "Đổi ghi chú") { $0.note = "mới" }
        #expect(store.library.instances.map(\.note) == ["mới", "mới", "mới"])
        try await wait { !store.isSaving }
        #expect(store.library.instances.map(\.note) == ["mới", "", ""])
        #expect(store.failures.map(\.title) == ["Không lưu được thay đổi của 2 trong 3 instance"])
        #expect(store.failures.map(\.why) == ["Quay (id ...22bb), Quay (id ...33cc): Đang sao lưu hoặc khôi phục, hãy chờ xong"])
    }

    @Test func aRefusedCreateSaysWhyInVietnamese() async throws {
        let backend = try Refusing([])
        backend.broken = "instance 2 of 9: its data is in use: stop it first"
        #expect(Refused(why: backend.broken!).localizedDescription == "Instance thứ 2 trong 9: Dữ liệu đang được dùng, hãy dừng nó trước")
    }
}
