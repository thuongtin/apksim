import Foundation
@testable import ManagerCore
import Testing
@testable import ApksimManager

/// What the window says when apksim refuses something, and what can be taken back.
@MainActor @Suite struct StoreTests {
    private let ids = ["i00000011aa", "i00000022bb", "i00000033cc"]

    /// On a Mac with memory to spare, whichever this one is: CI's has too little for an Android emulator, and there each
    /// launch would wait in the queue.
    private func store(_ backend: Refusing, freeMB: @escaping () -> Int = { 90_000 }) -> Store {
        Store(backend, NoSettings(), freeMB: freeMB)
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

    @Test func theDataIsMeasuredAgainAfterABackupOrARestore() async throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: "measure-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        func grow(_ name: String) { try? Data(count: 1 << 20).write(to: folder.appending(path: name)) }
        grow("a")
        let backend = try Refusing([ids[0]])
        backend.rows[ids[0]]!.details!.data = folder.path
        let store = store(backend)
        func size() -> Double { store.byID[ids[0]]?.dataMB ?? 0 }
        try await wait { size() > 0 }
        // One from the command line: only its stage is seen.
        var row = backend.rows[ids[0]]!
        row.details!.stage = "restore"
        backend.hear(.event(.changed(row)))
        grow("b")
        row.details!.stage = nil
        backend.hear(.event(.changed(row)))
        try await wait { size() >= 2 }
        // Its own, over before any reading showed a stage.
        backend.restoring = { grow("c") }
        store.restore(ids[0])
        try await wait { size() >= 3 }
    }

    @Test func aCopyIsSaidOnTheDesk() throws {
        var row = try Refusing([ids[0]]).rows[ids[0]]!
        row.details!.stage = "backup"
        let store = store(try Refusing([]))
        let i = Instance(row)
        let model = DeskModel(i, name: "Quay", detail: store.stateDetail(i), symbol: "app", isSelected: false, push: nil)
        #expect(model.status == "Đang sao lưu" && model.isCopying)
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
        #expect(tags(store) == [["cũ"], ["mới"], []] && said(store) == ["Đã hoàn tác thêm tag cho 2 instance"])
        try await wait { !store.isSaving }
        #expect(ids.map { backend.rows[$0]!.details!.tags } == [["cũ"], ["mới"], []])
        // Pressed twice it does nothing more, and Edit > Undo goes on with what came before.
        store.takeBack(notice.id)
        #expect(undo.undoActionName == "Đổi ghi chú")
        undo.undo()
        #expect(store.byID[ids[2]]?.note == "" && tags(store) == [["cũ"], ["mới"], []])
    }

    /// Two that differ only after the length a tag is cut to are one, to apksim too.
    @Test func longTagsThatAreTheSameAfterTheCutAreOne() async throws {
        let backend = try Refusing(ids), store = store(backend), long = String(repeating: "a", count: Labels.longestTag)
        store.addTags([ids[0]], [long + "1", long + "2"])
        #expect(tags(store)[0] == [long] && said(store) == ["Đã thêm tag \(long) cho Quay"])
        store.takeBack(try #require(store.notices.all.shown.first).id)
        #expect(tags(store)[0] == [])
        try await wait { !store.isSaving }
    }

    // MARK: Names that differ only in case

    private func category(_ store: Store, _ n: Int) -> String? { store.byID[ids[n]]?.categoryID }

    /// Swift takes two spellings of one letter in Unicode for equal; apksim does not, so what is saved is compared by scalars.
    @Test func aCategoryIsTheOneThereIs() async throws {
        let backend = try Refusing(ids)
        backend.rows[ids[0]]!.details!.category = "Hồi quy"
        let store = store(backend)
        for wanted in ["hồi quy", " HỒI QUY ", "Hồi quy".decomposedStringWithCanonicalMapping] {
            store.setCategory([ids[1]], nil)
            store.setCategory([ids[1]], wanted)
            #expect(Array(category(store, 1)!.unicodeScalars) == Array("Hồi quy".unicodeScalars), "\(wanted)")
        }
        #expect(store.library.categories.map(\.name) == ["Hồi quy"])
        // Another accent is another name.
        store.setCategory([ids[1]], "Ma")
        store.setCategory([ids[2]], "Mã")
        #expect(category(store, 1) == "Ma" && category(store, 2) == "Mã")
        #expect(Set(store.library.categories.map(\.name)) == ["Hồi quy", "Ma", "Mã"])
        try await wait { !store.isSaving }
    }

    @Test func aCategoryIsRenamedToAnotherCaseOfItselfButNotOfAnother() async throws {
        let backend = try Refusing(ids)
        backend.rows[ids[0]]!.details!.category = "hồi quy"
        backend.rows[ids[1]]!.details!.category = "Bản thử"
        let store = store(backend)
        store.renameCategory("hồi quy", "Hồi quy")
        #expect(category(store, 0) == "Hồi quy" && store.failures.isEmpty)
        store.renameCategory("Bản thử", "hồi QUY")
        #expect(category(store, 1) == "Bản thử" && store.failures.map(\.why) == ["Đã có category Hồi quy."])
        store.renameCategory("Bản thử", "Bản thu")
        #expect(category(store, 1) == "Bản thu" && store.failures.count == 1)
        #expect(store.addCategory("HỒI QUY") == "HỒI QUY 2")
        try await wait { !store.isSaving }
    }

    /// "Chưa xếp" is the choice of no category: a category of that name would be a second one beside it.
    @Test(arguments: ["Chưa xếp", "chua xep", "CHƯA XẾP", "  Chưa Xếp  "]) func noCategoryIsRenamedOrAddedAsNone(_ name: String) async throws {
        let backend = try Refusing(ids)
        backend.rows[ids[0]]!.details!.category = "Bản thử"
        let store = store(backend)
        store.renameCategory("Bản thử", name)
        #expect(category(store, 0) == "Bản thử" && store.library.categories.map(\.name) == ["Bản thử"])
        #expect(store.failures.map(\.why) == ["\"Chưa xếp\" là chỗ của instance chưa có category, không đặt làm tên được."])
        #expect(store.addCategory(name) == nil)
        #expect(store.library.categories.map(\.name) == ["Bản thử"] && store.failures.count == 2)
    }

    @Test func aTagIsTheOneThereIs() async throws {
        let backend = try Refusing(ids)
        backend.rows[ids[0]]!.details!.tags = ["Smoke", "smoke"]  // kept as they are: nothing here joins what there is
        backend.rows[ids[1]]!.details!.tags = ["Ưu tiên"]
        let store = store(backend)
        store.addTags([ids[1], ids[2]], ["ưu tiên", "mới", "MỚI"])
        #expect(tags(store) == [["Smoke", "smoke"], ["Ưu tiên", "mới"], ["Ưu tiên", "mới"]])
        store.setTags(ids[0], ["Smoke", "smoke", "ưu TIÊN", "Uu tien"])
        #expect(tags(store)[0] == ["Smoke", "smoke", "Ưu tiên", "Uu tien"])
        store.addTags([ids[1]], ["SMOKE"])
        #expect(tags(store)[1] == ["Ưu tiên", "mới", "Smoke"])
        store.addTags([ids[1]], ["smoke"])
        #expect(tags(store)[1] == ["Ưu tiên", "mới", "Smoke"])
        try await wait { !store.isSaving }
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

    /// Somebody changes one from the command line, and deletes another.
    @Test func takingBackLeavesWhatWasChangedSinceAlone() async throws {
        let backend = try Refusing(ids), store = store(backend), (undo, step) = undo(store)
        step { store.setCategory(Set(ids), "A") }
        let notice = try #require(store.notices.all.shown.first)
        try await wait { !store.isSaving }
        backend.rows[ids[1]]!.details!.category = "B"
        backend.hear(.event(.changed(backend.rows[ids[1]]!)))
        backend.hear(.event(.deleted(ids[2])))
        #expect(store.byID[ids[1]]?.categoryID == "B" && store.byID[ids[2]] == nil)
        store.takeBack(notice.id)
        #expect(store.byID[ids[0]]?.categoryID == nil && store.byID[ids[1]]?.categoryID == "B" && store.byID.count == 2)
        let said = try #require(store.notices.all.shown.first)
        #expect(said.title == "Đã hoàn tác đổi category cho Quay" && said.action == nil)
        #expect(said.detail == "1 instance có thay đổi mới hơn nên giữ nguyên, 1 instance đã bị xóa")
        #expect(!undo.canUndo)
        try await wait { !store.isSaving }
        #expect(backend.rows[ids[1]]!.details!.category == "B")
    }

    @Test func editUndoSaysWhatItLeftAlone() async throws {
        let backend = try Refusing(ids), store = store(backend), (undo, step) = undo(store)
        step { store.addTags([ids[0]], ["mới"]) }
        try await wait { !store.isSaving }
        store.notices.closeAll()
        backend.rows[ids[0]]!.details!.tags = ["mới", "khác"]
        backend.hear(.event(.changed(backend.rows[ids[0]]!)))
        undo.undo()
        #expect(tags(store)[0] == ["mới", "khác"])
        #expect(store.notices.all.shown.map(\.title) == ["Không còn gì để hoàn tác"])
        #expect(store.notices.all.shown.map(\.detail) == ["1 instance có thay đổi mới hơn nên giữ nguyên"])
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

    // MARK: The APKs apksim keeps

    /// Closed instances from before there were copies.
    private func early(_ ids: [String]) throws -> Refusing {
        let backend = try Refusing(ids)
        for id in ids { backend.rows[id]!.details!.kept = false }
        return backend
    }

    @Test func instancesFromBeforeGetCopiesOnce() async throws {
        let backend = try early(ids)
        backend.refusals[ids[0]] = "\(ids[0]): its APK is gone: /a.apk"
        backend.codes[ids[0]] = "no-apk"
        backend.refusals[ids[1]] = "cannot keep a copy of the APK: No space left on device"
        backend.codes[ids[1]] = "no-space"
        let store = store(backend)
        try await wait { store.byID[ids[2]]?.kept == true }
        #expect(backend.log == ids.map { "apk \($0) /a.apk" })
        #expect(store.byID[ids[2]]?.apk == "/kept/a.apk")
        // The one that lost its file says so and is among those that need somebody. One without room opens as before.
        #expect(store.byID[ids[0]]?.state == .failed && store.byID[ids[0]]?.fault?.needsAPK == true)
        #expect(store.byID[ids[1]]?.state == .stopped && store.failures.isEmpty)
        backend.hear(.event(.tick))
        #expect(backend.log.count == 3)
    }

    @Test func anInstanceWaitsForItsCopy() async throws {
        for (command, run) in [("start", { $0.start([$1]) }), ("delete", { $0.delete([$1]) })] as [(String, (Store, String) -> Void)] {
            let backend = try early([ids[0]])
            backend.heldAPKs = [ids[0]]
            let store = store(backend)
            try await wait { !backend.log.isEmpty }
            run(store, ids[0])
            try await Task.sleep(for: .milliseconds(50))
            #expect(backend.log == ["apk \(ids[0]) /a.apk"])
            backend.heldAPKs = []
            try await wait { backend.log.count == 2 }
            #expect(backend.log.last == "\(command) \(ids[0])")
        }
    }

    /// A backup that waits for one instance's copy is not refused because the next one's is being made.
    @Test func noCopyIsMadeOfWhatIsBackedUp() async throws {
        let backend = try early([ids[0], ids[1]])
        (backend.heldAPKs, backend.isBackupHeld) = ([ids[0]], true)
        let store = store(backend)
        try await wait { !backend.log.isEmpty }
        store.backUp([ids[0], ids[1]])
        backend.heldAPKs = []
        try await wait { backend.log.contains("backup \(ids[1])") }
        try await Task.sleep(for: .milliseconds(50))
        #expect(backend.log == ["apk \(ids[0]) /a.apk", "backup \(ids[0])", "backup \(ids[1])"])
        backend.isBackupHeld = false
        try await wait { store.byID[ids[1]]?.kept == true }
        #expect(store.failures.isEmpty)
    }

    /// The copy that waited for a change of the APK must not put the earlier APK back.
    @Test func anAPKChosenMeanwhileStays() async throws {
        let backend = try early([ids[0], ids[1]])
        backend.heldAPKs = [ids[0], ids[1]]
        let store = store(backend)
        try await wait { !backend.log.isEmpty }
        let file = FileManager.default.temporaryDirectory.appending(path: "apksim-\(UUID()).apk")
        try Data("x".utf8).write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        store.changeAPK(ids[1], AppFiles([file]))
        try await wait { backend.log.count == 2 }
        backend.heldAPKs = [ids[1]]
        try await wait { store.byID[ids[0]]?.kept == true }
        backend.heldAPKs = []
        try await wait { said(store).contains("Đã đổi APK của Quay") }
        try await Task.sleep(for: .milliseconds(50))
        #expect(backend.log == ["apk \(ids[0]) /a.apk", "apk \(ids[1]) \(file.path)"])
        #expect(store.byID[ids[1]]?.apk == Refusing.copy(file.path))
    }

    /// Whatever its row says meanwhile, or it would be copied for ever and the others never.
    @Test func aCopyThatFailsIsNotTriedAgainAndTheOthersGetTheirs() async throws {
        let backend = try early(ids)
        backend.seemsOpen = true
        backend.refusals[ids[0]] = "cannot keep a copy of the APK: No space left on device"
        backend.codes[ids[0]] = "no-space"
        let store = store(backend)
        try await wait { backend.log.count >= 3 }
        try await Task.sleep(for: .milliseconds(200))
        #expect(backend.log == ids.map { "apk \($0) /a.apk" })
        #expect(store.byID[ids[1]]?.kept == true && store.byID[ids[2]]?.kept == true)
        // Nor when it was opened and closed since: that start tried it.
        var row = backend.rows[ids[0]]!
        row.state = "running"
        backend.hear(.event(.changed(row)))
        backend.hear(.event(.changed(backend.rows[ids[0]]!)))
        try await Task.sleep(for: .milliseconds(50))
        #expect(backend.log.count == 3)
    }

    @Test func oneThatWasOpenGetsItsCopyWhenItCloses() async throws {
        let backend = try early([ids[0]])
        backend.refusals[ids[0]] = "\(ids[0]) is open: stop it first"
        backend.codes[ids[0]] = "open"
        let store = store(backend)
        try await wait { backend.log.count == 1 }
        var row = backend.rows[ids[0]]!
        row.state = "running"
        backend.hear(.event(.changed(row)))
        backend.refusals = [:]
        backend.hear(.event(.changed(backend.rows[ids[0]]!)))
        try await wait { store.byID[ids[0]]?.kept == true }
        #expect(backend.log.count == 2)
    }

    @Test func aLaunchWaitsForMemory() async throws {
        let backend = try Refusing([ids[0]])
        backend.rows[ids[0]]!.details!.kept = true
        var free = 1_000
        let store = store(backend) { free }
        store.start([ids[0]])
        try await Task.sleep(for: .milliseconds(50))
        #expect(store.byID[ids[0]]?.state == .queued && store.isShortOfMemory && backend.log.isEmpty)
        free = 90_000
        backend.hear(.event(.tick))
        try await wait { backend.log == ["start \(ids[0])"] }
        #expect(!store.isShortOfMemory)
    }

    @Test func aProxySaysWhatItDoesNotCoverOnceForEachStart() async throws {
        let backend = try Refusing(ids)
        backend.refusals[ids[2]] = "\(ids[2]): an Android emulator"
        let store = store(backend)
        func start(_ those: [String]) async throws -> Int {
            let before = backend.log.count
            store.start(Set(those))
            // Two emulators at a time: the queue takes these in parts.
            try await wait { backend.log.count == before + those.count && store.queue.starting.isEmpty }
            return store.notices.all.shown.count { $0.detail == "Kết nối riêng của app không qua proxy này" }
        }
        #expect(try await start([ids[0]]) == 0)
        backend.browserProxy = true
        #expect(try await start([ids[2]]) == 0)
        #expect(try await start(ids) == 1)
        #expect(said(store).last == "Đã mở với proxy cho trình duyệt và WebView")
        #expect(try await start([ids[1]]) == 2)
    }

    @Test func anInstanceThatLostItsAPKGetsItAgain() async throws {
        let backend = try Refusing([ids[0]])
        backend.rows[ids[0]]!.details!.kept = true
        backend.refusals[ids[0]] = "\(ids[0]): its APK is gone: /a.apk"
        backend.codes[ids[0]] = "no-apk"
        let store = store(backend)
        store.start([ids[0]])
        try await wait { store.byID[ids[0]]?.fault?.needsAPK == true }
        let file = FileManager.default.temporaryDirectory.appending(path: "apksim-\(UUID()).apk")
        try Data("x".utf8).write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        // The wrong one first: it is told, and the instance still needs one.
        backend.refusals[ids[0]] = "\(ids[0]): that APK is another app: dev.a, not dev.b"
        backend.codes[ids[0]] = "other-app"
        store.changeAPK(ids[0], AppFiles([file]))
        try await wait { !store.failures.isEmpty }
        #expect(store.failures == [Failure(title: "Không đổi được APK của Quay", why: "File APK đã chọn là app khác: dev.a, không phải dev.b")])
        #expect(store.byID[ids[0]]?.fault?.needsAPK == true && !store.notices.all.shown.contains { $0.kind == .busy })
        backend.refusals = [:]
        store.changeAPK(ids[0], AppFiles([file]))
        try await wait { said(store).contains("Đã đổi APK của Quay") }
        #expect(store.byID[ids[0]]?.state == .stopped && store.byID[ids[0]]?.fault == nil)
        #expect(store.byID[ids[0]]?.apk == Refusing.copy(file.path))
    }

    /// Instances say only the copy, so the chosen file must not be listed as another app.
    @Test func anAppIsListedOnceWithItsCopy() async throws {
        let backend = try Refusing([]), settings = SomeSettings()
        backend.keeps = true
        let store = Store(backend, settings)
        let file = FileManager.default.temporaryDirectory.appending(path: "apksim-\(UUID()).apk")
        try Data("x".utf8).write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        #expect(try await store.addApps(in: AppFiles([file])) == [file.path])
        #expect(store.library.apps.map(\.apk) == [file.path])
        _ = try await store.createInstances([NewInstance(apk: file.path, name: "a", device: "galaxy-s25", tags: [])])
        #expect(store.library.apps.map(\.id) == ["dev.example.app"])
        #expect(Store(backend, settings).library.apps.map(\.id) == ["dev.example.app"])  // the next time as well
        // The copy that this backend tells of is not there, so the file counts as another build.
        #expect(try await store.addApps(in: AppFiles([file])) == [file.path])
        #expect(store.library.apps.count == 2)
    }
}
