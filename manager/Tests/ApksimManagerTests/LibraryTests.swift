import Foundation
@testable import ManagerCore
import Testing
@testable import ApksimManager

/// The library of APKs, as the form and its own sheet have it.
@MainActor @Suite struct LibraryTests {
    private let app = "dev.example.app"

    private func kept(_ name: String, _ version: String, used: Double) -> KeptAPK {
        KeptAPK(id: Refusing.id("/\(name).apk"), apk: Refusing.copy("/\(name).apk"), used: used, bytes: 1_000_000, package: app, label: "Quay", version: version)
    }

    private func opened(_ backend: Refusing) async throws -> Store {
        let store = Store(backend, NoSettings())
        try await wait { store.knowsLibrary }
        return store
    }

    /// The instance has the new build, and the form is given the old one: that is what new instances get.
    @Test func anOlderBuildIsChosenLikeAnyApp() async throws {
        let backend = try Refusing(["i1"]), store: Store
        (backend.rows["i1"]!.details!.app.apk, backend.rows["i1"]!.details!.kept) = (Refusing.copy("/new.apk"), true)
        backend.library = [kept("new", "2.0", used: 9), kept("old", "1.0", used: 3)]
        store = try await opened(backend)
        let old = Refusing.copy("/old.apk")
        #expect(store.picks.map(\.id) == [app, old] && store.picks.map(\.title) == ["Quay 2.0", "Quay 1.0"])
        #expect(store.usersOfAPKs[Refusing.copy("/new.apk")]?.map(\.id) == ["i1"])
        #expect(store.catalog.apps[old] == nil && store.builds(in: [app, old, "/typed.apk"]) == [old])

        store.pick([old])
        var spec = BatchSpec()
        (spec.appIDs, spec.deviceIDs, spec.pattern) = ([app], ["galaxy-s25"], "{app} {n}")
        spec = store.listed(spec, adding: [old])
        #expect(spec.appIDs == [app, old])
        #expect(BatchPlan(spec, store.library).batches(spec, store.library).map(\.app.apk) == [Refusing.copy("/new.apk"), old])
        #expect(store.picks.map(\.id) == [app, old])
        store.forgetPicks()
        #expect(store.catalog.apps[old] == nil && store.picks.map(\.id) == [app, old])
    }

    @Test func anApksimWithoutALibraryWorksAsBefore() async throws {
        let store = try await opened(try Refusing(["i1"]))
        #expect(store.libraryProblem?.contains("chưa có kho APK") == true && store.kept.isEmpty)
        #expect(store.picks.map(\.id) == [app])
    }

    /// Nobody asks for the library again, and what an instance was just made of is in it.
    @Test func whatInstancesAreMadeOfComesIntoIt() async throws {
        let backend = try Refusing([])
        (backend.keeps, backend.library) = (true, [])
        let store = try await opened(backend)
        backend.library = [kept("a", "1.0", used: 1)]
        _ = try await store.createInstances([NewInstance(apk: "/a.apk", name: "a", device: "galaxy-s25", tags: [])])
        try await wait { store.kept.count == 1 }
        #expect(store.picks.map(\.title) == ["Quay 1.0"])
    }

    /// The copy was made after apksim had read the library for its first answer.
    @Test func whatComesDuringTheFirstReadingIsNotMissed() async throws {
        let backend = try Refusing(["i1"])
        (backend.isLibraryHeld, backend.library) = (true, [])
        let store = Store(backend, NoSettings())
        try await wait { backend.libraryReadings == 1 }
        #expect(!store.knowsLibrary)
        backend.library = [kept("new", "2.0", used: 9)]
        (backend.rows["i1"]!.details!.app.apk, backend.rows["i1"]!.details!.kept) = (Refusing.copy("/new.apk"), true)
        backend.hear(.event(.changed(backend.rows["i1"]!)))
        backend.isLibraryHeld = false
        try await wait { store.kept.count == 1 }
        #expect(store.picks.map(\.title) == ["Quay 2.0"])
    }

    @Test func addsAndDeletes() async throws {
        let backend = try Refusing([])
        backend.library = [kept("used", "1.0", used: 1)]
        backend.refusals = [Refusing.id("/used.apk"): "instances use it: i0123456789"]
        let store = try await opened(backend)
        let file = FileManager.default.temporaryDirectory.appending(path: "apksim-\(UUID()).apk")
        try Data("a".utf8).write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }

        let first = await store.addToLibrary(AppFiles([file])), id = Refusing.id(file.path)
        #expect(first.ids == [id] && first.said == "Đã thêm 1 APK" && !first.isWrong && store.kept.count == 2)
        #expect(await store.addToLibrary(AppFiles([file])).said == "1 APK đã có sẵn")
        // The file's name is said once, and not where it lies.
        backend.refusals[file.path] = "cannot read the APK \(file.path): File is not a zip file"
        let broken = await store.addToLibrary(AppFiles([file]))
        #expect(broken.isWrong && broken.said == "\(file.lastPathComponent): Không đọc được APK: File hỏng hoặc không phải APK")

        let refused = await store.deleteFromLibrary([Refusing.id("/used.apk")])
        #expect(refused.isWrong && refused.said == "Quay 1.0: Còn instance đang dùng: i0123456789" && store.kept.count == 2)
        #expect(await store.deleteFromLibrary([id]).said == "Đã xóa 1 APK")
        #expect(store.kept.map(\.version) == ["1.0"] && !store.picks.contains { $0.id == Refusing.copy(file.path) })
    }

    /// It names one, counts several, and is not asked about one that an instance has.
    @Test func asksBeforeItDeletes() throws {
        func line(_ name: String, _ users: String...) -> LibrarySheet.Line { .init(apk: kept(name, "1.0", used: 1), users: users) }
        let one = try #require(LibrarySheet.Removal([line("a")])), two = try #require(LibrarySheet.Removal([line("a"), line("b")]))
        #expect(one.title == "Xóa Quay 1.0 khỏi kho?" && one.text.hasPrefix("Giải phóng tối đa \(Format.megabytes(1)). "))
        #expect(two.title == "Xóa 2 APK khỏi kho?" && two.text.hasPrefix("Giải phóng tối đa \(Format.megabytes(2)). "))
        #expect(two.apks.map(\.id) == [Refusing.id("/a.apk"), Refusing.id("/b.apk")])
        #expect(LibrarySheet.Removal([]) == nil && LibrarySheet.Removal([line("a"), line("b", "Máy 1")]) == nil)
    }

    /// A file chosen before, whose copy is deleted from the library, is not offered as itself again.
    @Test func aDeletedOneIsNotOfferedAsItsFile() async throws {
        let backend = try Refusing([])
        (backend.keeps, backend.library) = (true, [])
        let store = try await opened(backend), file = FileManager.default.temporaryDirectory.appending(path: "apksim-\(UUID()).apk")
        try Data("a".utf8).write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        _ = try await store.addApps(in: AppFiles([file]))
        #expect(store.picks.map(\.id) == [file.path])
        backend.library = [KeptAPK(id: "x", apk: Refusing.copy(file.path), package: app, label: "Quay")]
        let id = try await store.createInstances([NewInstance(apk: file.path, name: "a", device: "galaxy-s25", tags: [])])[0]
        try await wait { store.kept.count == 1 }
        store.delete([id])
        try await wait { store.library.instances.isEmpty }
        #expect(store.picks.count == 1 && store.file(ofPick: store.picks[0].id) == Refusing.copy(file.path))
        #expect(await !store.deleteFromLibrary(["x"]).isWrong)
        #expect(store.picks.isEmpty)
    }
}
