import Foundation
@testable import ManagerCore
import Testing
@testable import ApksimManager

/// What the window says when apksim refuses something, and what can be taken back.
@MainActor @Suite struct StoreTests {
    /// Keeps nothing, and reads nothing of what the app has kept on this Mac.
    private final class NoSettings: UserDefaults {
        override func data(forKey key: String) -> Data? { nil }
        override func set(_ value: Any?, forKey key: String) {}
    }

    /// Closed Android emulators, all called "Quay". It answers for each what `refusals` says, nothing for those in
    /// `unsaid`, or fails as a whole. What it is told to create it makes, but for the APKs in `refusals`.
    private final class Refusing: Backend {
        let apps: [AppInfo] = []
        var rows: [String: Row] = [:], refusals: [String: String] = [:], broken: String?, unsaid: Set<String> = []
        /// While true, `create` does not answer.
        var isHeld = false

        init(_ ids: [String]) throws {
            for id in ids { rows[id] = try Self.row(id, "Quay", "/a.apk") }
        }

        private static func row(_ id: String, _ name: String, _ apk: String) throws -> Row {
            try JSONDecoder().decode(Row.self, from: Data("""
                {"id": "\(id)", "slot": "\(id)", "name": "\(name)", "tags": [], "note": "", "kind": "emulator", "backup": 5,
                 "app": {"apk": "\(apk)", "package": "dev.example.app"}, "device": "medium_phone", "identity": {},
                 "created": 1, "state": "stopped", "data": "", "log": ""}
                """.utf8))
        }

        private func answer(_ ids: [String]) throws -> [Outcome] {
            if let broken { throw Refused(why: broken) }
            return ids.filter { !unsaid.contains($0) }.map { Outcome(id: $0, ok: refusals[$0] == nil, error: refusals[$0]) }
        }

        func watch(_ hear: @escaping @MainActor (Heard) -> Void) { hear(.event(.snapshot(Array(rows.values)))) }
        func list(_ ids: [String]) async throws -> [Row] { ids.compactMap { rows[$0] } }
        func inspect(_ apks: [String]) async throws -> [AppFile] { [] }
        func create(_ new: [NewInstance]) async throws -> [Row] {
            while isHeld { try await Task.sleep(for: .milliseconds(5)) }
            if let why = broken ?? new.lazy.compactMap({ self.refusals[$0.apk] }).first { throw Refused(why: why) }
            return try new.map {
                let row = try Self.row("new-\($0.name)", $0.name, $0.apk)
                rows[row.id] = row
                return row
            }
        }
        func set(_ id: String, _ labels: Labels) async throws -> Row {
            if let why = broken ?? refusals[id] { throw Refused(why: why) }
            (rows[id]!.details!.name, rows[id]!.details!.category) = (labels.name, labels.category)
            (rows[id]!.details!.tags, rows[id]!.details!.note) = (labels.tags, labels.note)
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
        try #require(done())
    }

    private func said(_ store: Store) -> [String] { store.notices.all.shown.map(\.title) }

    @Test func oneThatIsNotDeletedStaysAndIsNamed() async throws {
        let backend = try Refusing(ids)
        backend.refusals[ids[1]] = "\(ids[1]): not all deleted: [Errno 13] Permission denied: '/x'"
        let store = store(backend)
        store.delete(Set(ids))
        try await wait { !store.failures.isEmpty }
        #expect(store.library.instances.map(\.id) == [ids[1]])
        #expect(store.failures.map(\.title) == ["Không xóa được Quay (id ...22bb)"])
        #expect(store.failures.map(\.why) == ["Chưa xóa hết: Không có quyền truy cập: '/x'"])
        #expect(said(store) == ["Đã xóa 2 instance"])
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
        #expect(said(store).isEmpty)
    }

    @Test func labelsThatAreNotSavedGoBackAndAreToldTogether() async throws {
        let backend = try Refusing(ids)
        for id in ids.dropFirst() { backend.refusals[id] = "\(id) is being backed up or restored: wait for that" }
        let store = store(backend)
        store.addTags(Set(ids), ["mới"])
        #expect(tags(store) == [["mới"], ["mới"], ["mới"]] && said(store) == ["Đã thêm tag mới cho 3 instance"])
        try await wait { !store.isSaving }
        #expect(tags(store) == [["mới"], [], []])
        // It does not offer to take back what did not happen as it says.
        #expect(said(store).isEmpty)
        #expect(store.failures.map(\.title) == ["Không lưu được thay đổi của 2 trong 3 instance"])
        #expect(store.failures.map(\.why) == ["Quay (id ...22bb), Quay (id ...33cc): Đang sao lưu hoặc khôi phục, hãy chờ xong"])
    }

    // MARK: Taking back

    private func tags(_ store: Store) -> [[String]] { ids.map { store.byID[$0]?.tags ?? [] } }

    /// An undo manager with a step for each `step`, as each event of a window makes one.
    private func undo(_ store: Store) -> (UndoManager, (() -> Void) -> Void) {
        let undo = UndoManager()
        undo.groupsByEvent = false
        store.undo = undo
        return (undo, { change in
            undo.beginUndoGrouping()
            change()
            undo.endUndoGrouping()
        })
    }

    @Test func aNoticeGivesEachItsOwnTagsBack() async throws {
        let backend = try Refusing(ids)
        backend.rows[ids[0]]!.details!.tags = ["cũ"]
        backend.rows[ids[1]]!.details!.tags = ["mới"]
        let store = store(backend), (undo, step) = undo(store)
        step { store.setNote(ids[2], "giữ") }
        step { store.addTags(Set(ids), ["mới"]) }
        #expect(tags(store) == [["cũ", "mới"], ["mới"], ["mới"]])
        // The one that had it is not counted.
        let notice = try #require(store.notices.all.shown.first)
        #expect(notice.title == "Đã thêm tag mới cho 2 instance" && notice.action == .undo)
        store.takeBack(notice.id)
        #expect(tags(store) == [["cũ"], ["mới"], []] && said(store) == ["Đã hoàn tác: thêm tag"])
        try await wait { !store.isSaving }
        #expect(ids.map { backend.rows[$0]!.details!.tags } == [["cũ"], ["mới"], []])
        // Pressed twice it does nothing more, and Edit > Undo goes on with what came before.
        store.takeBack(notice.id)
        #expect(undo.undoActionName == "Đổi ghi chú")
        undo.undo()
        #expect(store.byID[ids[2]]?.note == "" && tags(store) == [["cũ"], ["mới"], []])
    }

    @Test func editUndoAndRedoGiveEachItsOwnCategory() async throws {
        let backend = try Refusing(ids)
        backend.rows[ids[0]]!.details!.category = "A"
        let store = store(backend), (undo, step) = undo(store)
        func categories() -> [String?] { ids.map { store.byID[$0]?.labels.category } }
        step { store.setCategory(Set(ids), "B") }
        #expect(categories() == ["B", "B", "B"] && said(store) == ["Đã chuyển 3 instance vào B"])
        undo.undo()
        // The notice's button would do it a second time.
        #expect(categories() == ["A", nil, nil] && said(store).isEmpty)
        undo.redo()
        #expect(categories() == ["B", "B", "B"])
        undo.undo()
        #expect(categories() == ["A", nil, nil])
        try await wait { !store.isSaving }
        #expect(ids.map { backend.rows[$0]!.details!.category } == ["A", nil, nil])
    }

    @Test func aLaterEditOfTheSameInstanceEndsTheOffer() async throws {
        let store = store(try Refusing(ids)), (_, step) = undo(store)
        step { store.setCategory([ids[0]], "A") }
        step { store.setCategory([ids[1]], "B") }
        #expect(Set(said(store)) == ["Đã chuyển Quay vào A", "Đã chuyển Quay vào B"])
        step { store.setCategory([ids[0]], "C") }
        #expect(Set(said(store)) == ["Đã chuyển Quay vào B", "Đã chuyển Quay vào C"])
    }

    // MARK: Several apps

    private func batches(_ names: [String]) -> [AppBatch] {
        names.map { name in
            AppBatch(app: AppInfo(id: "/\(name).apk", name: name, apk: "/\(name).apk"),
                     instances: [NewInstance(apk: "/\(name).apk", name: name, device: "galaxy-s25", tags: [])])
        }
    }

    @Test func anAppThatIsRefusedLeavesTheOthersAlone() async throws {
        let backend = try Refusing([])
        backend.refusals["/b.apk"] = "cannot save: [Errno 28] No space left on device"
        let store = store(backend)
        store.adder.add(batches(["a", "b", "c"]), opens: false)
        try await wait { !store.failures.isEmpty }
        #expect(Set(store.library.instances.map(\.name)) == ["a", "c"] && store.selection == ["new-a", "new-c"])
        #expect(store.failures == [Failure(title: "Không thêm được b", why: "Không lưu được: Hết chỗ trên ổ đĩa")])
        // The card stays until it is closed.
        #expect(store.adder.job?.title == "Đã thêm 2 trên 3 app")
        store.adder.close()
        #expect(store.adder.job == nil)
    }

    @Test func cancellingMidwayKeepsWhatIsMade() async throws {
        let backend = try Refusing([])
        backend.isHeld = true
        let store = store(backend)
        store.adder.add(batches(["a", "b", "c"]), opens: true)
        #expect(Set(store.adder.reserved) == ["a", "b", "c"])
        try await wait { store.adder.job?.entries[0].phase == .creating }
        store.adder.cancel()
        #expect(store.adder.job?.isOver == false && store.adder.reserved == ["a"])
        backend.isHeld = false
        try await wait { store.adder.job?.isOver == true }
        #expect(store.adder.job?.entries.map(\.phase) == [.made(["new-a"]), .cancelled, .cancelled])
        #expect(store.library.instances.map(\.name) == ["a"] && store.queue.waiting.isEmpty && store.failures.isEmpty)
        #expect(store.adder.job?.title == "Đã thêm 1 trên 3 app")
    }

    @Test func whenAllAreThereALineSaysSo() async throws {
        let backend = try Refusing(ids)
        backend.isHeld = true
        let store = store(backend)
        store.adder.add(batches(["a"]), opens: false)
        // More of them join those that are being added, and somebody who goes on to something else is left there.
        store.adder.add(batches(["b"]), opens: false)
        #expect(store.adder.job?.entries.count == 2)
        try await wait { store.adder.job?.entries[0].phase == .creating }
        #expect(store.adder.job?.entries[1].phase == .waiting)  // one after another
        store.selection = [ids[0]]
        backend.isHeld = false
        try await wait { store.adder.job == nil }
        #expect(said(store) == ["Đã thêm 2 app"])
        try await wait { store.library.instances.count == 5 }
        #expect(store.selection == [ids[0]])
    }

    @Test func aRefusedCreateSaysWhyInVietnamese() async throws {
        let backend = try Refusing([])
        backend.broken = "instance 2 of 9: its data is in use: stop it first"
        #expect(Refused(why: backend.broken!).localizedDescription == "Instance thứ 2 trong 9: Dữ liệu đang được dùng, hãy dừng nó trước")
    }
}
