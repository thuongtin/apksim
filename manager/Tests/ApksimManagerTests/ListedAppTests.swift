import Foundation
@testable import ManagerCore
import Testing
@testable import ApksimManager

/// What the batch form has while instances come and go. They are all of one app, whatever file they are made of.
@MainActor @Suite struct ListedAppTests {
    private let app = "dev.example.app"

    private func new(_ file: String, _ name: String) -> NewInstance {
        NewInstance(apk: file, name: name, device: "galaxy-s25", tags: [])
    }

    /// Files with something else in each, there while `run` runs.
    private func withFiles(_ names: String..., run: ([String]) async throws -> Void) async throws {
        let files = names.map { FileManager.default.temporaryDirectory.appending(path: "apksim-\(UUID())-\($0).apk") }
        for file in files { try Data(file.path.utf8).write(to: file) }
        defer { for file in files { try? FileManager.default.removeItem(at: file) } }
        try await run(files.map(\.path))
    }

    /// The form after these files are dropped on it.
    private func form(_ store: Store, _ files: String...) async throws -> BatchSpec {
        var spec = BatchSpec()
        (spec.deviceIDs, spec.pattern) = (["galaxy-s25"], "{app} {n}")
        return store.listed(spec, adding: try await store.addApps(in: AppFiles(files.map { URL(filePath: $0) })))
    }

    /// An instance made of `file` by something else, newer than those before.
    private func made(_ file: String, _ name: String, at time: Double, _ store: Store, _ backend: Refusing) async throws {
        let id = try await store.createInstances([new(file, name)])[0]
        backend.rows[id]!.details!.created = time
        backend.hear(.event(.changed(backend.rows[id]!)))
    }

    /// What the form would make instances of.
    private func apks(_ spec: BatchSpec, _ store: Store) -> [String] {
        BatchPlan(spec, store.library).batches(spec, store.library).map(\.app.apk)
    }

    /// The same file is dropped again while an instance is being made of it.
    @Test(arguments: [false, true]) func theFormKeepsAnAppThatIsMadeMeanwhile(keeps: Bool) async throws {
        let backend = try Refusing([]), store = Store(backend, NoSettings())
        backend.keeps = keeps
        try await withFiles("a", "b") { files in
            var spec = try await form(store, files[0], files[1])
            #expect(Set(spec.appIDs) == Set(files) && store.listed(spec) == spec)
            _ = try await store.createInstances([new(files[0], "a")])
            spec = store.listed(spec)
            #expect(Set(spec.appIDs) == [app, files[1]] && spec.replaced.isEmpty)
            #expect(apks(spec, store).count == 2)
            // The app once, though it is chosen as both, and nothing in the place of what is not known.
            spec = BatchSpec()
            spec.appIDs = [files[0], app, "typed"]
            #expect(store.listed(spec).appIDs == [app, "typed"])
        }
    }

    @Test(arguments: [false, true]) func theFormGoesBackToAFileWhoseInstanceIsGone(keeps: Bool) async throws {
        let backend = try Refusing([]), store = Store(backend, NoSettings())
        backend.keeps = keeps
        try await withFiles("a") { files in
            var spec = try await form(store, files[0])
            let ids = try await store.createInstances([new(files[0], "a")])
            spec = store.listed(spec)
            #expect(spec.appIDs == [app])
            backend.hear(.event(.deleted(ids[0])))
            spec = store.listed(spec)
            #expect(spec.appIDs == files && apks(spec, store) == files)
            #expect(BatchPlan(spec, store.library).canCreate)
        }
    }

    /// `first`: the file is dropped before there is an instance of it, or after.
    @Test(arguments: [false, true], [false, true]) func theFormKeepsTheBuildThatWasDropped(keeps: Bool, first: Bool) async throws {
        let backend = try Refusing([]), store = Store(backend, NoSettings())
        backend.keeps = keeps
        try await withFiles("v1", "v2") { files in
            var spec = BatchSpec()
            if first { spec = try await form(store, files[0]) }
            try await made(files[0], "a", at: 1, store, backend)
            spec = first ? store.listed(spec) : try await form(store, files[0])
            // The copy that this backend tells of is not there, so a file dropped after it counts as another build.
            #expect(spec.appIDs == (first || !keeps ? [app] : [files[0]]))
            try await made(files[1], "b", at: 2, store, backend)
            spec = store.listed(spec)
            #expect(apks(spec, store) == [files[0]] && spec.replaced.isEmpty)
            #expect(store.library.apps.count == 2)
            // And makes that one, without waiting for the form to be drawn again.
            #expect(await store.create(spec, start: false) == nil)
            #expect(backend.rows.values.count { $0.details?.app.apk == (keeps ? Refusing.copy(files[0]) : files[0]) } == 2)
        }
    }

    @Test func theFormKeepsBothBuildsThatWereDropped() async throws {
        let backend = try Refusing([]), store = Store(backend, NoSettings())
        backend.keeps = true
        try await withFiles("v1", "v2") { files in
            var spec = try await form(store, files[0], files[1])
            try await made(files[0], "a", at: 1, store, backend)
            spec = store.listed(spec)
            try await made(files[1], "b", at: 2, store, backend)
            spec = store.listed(spec)
            #expect(Set(apks(spec, store)) == [files[0], Refusing.copy(files[1])])
        }
    }

    /// Chosen from the list, it has no file to go back to.
    @Test func theFormSaysThatAnAppFromTheListHasAnotherAPK() async throws {
        let backend = try Refusing([]), store = Store(backend, NoSettings())
        backend.keeps = true
        func says(_ spec: BatchSpec) -> Bool { BatchPlan(spec, store.library).issues.contains { $0.code == "replaced" } }
        try await made("/v1.apk", "a", at: 1, store, backend)
        var spec = BatchSpec()
        (spec.appIDs, spec.deviceIDs) = ([app], ["galaxy-s25"])
        spec = store.listed(spec)
        try await made("/v1.apk", "b", at: 2, store, backend)
        spec = store.listed(spec)
        #expect(!says(spec))
        try await made("/v2.apk", "c", at: 3, store, backend)
        spec = store.listed(spec)
        #expect(says(spec) && spec.appIDs == [app] && BatchPlan(spec, store.library).canCreate)
        // Chosen again, it is the one there is now.
        spec.appIDs = []
        spec = store.listed(spec)
        spec.appIDs = [app]
        #expect(!says(store.listed(spec)))
    }

    /// apksim makes copies of the APKs of older instances while the form may be open.
    @Test func aCopyOfItsAPKIsNoOtherAPK() async throws {
        let backend = try Refusing(["1"]), store = Store(backend, NoSettings())
        var spec = BatchSpec()
        spec.appIDs = [app]
        spec = store.listed(spec)
        var row = backend.rows["1"]!
        row.details!.kept = false
        backend.hear(.event(.changed(row)))
        (row.details!.app.apk, row.details!.kept) = (Refusing.copy(row.details!.app.apk), true)
        backend.hear(.event(.changed(row)))
        spec = store.listed(spec)
        #expect(spec.appIDs == [app] && spec.replaced.isEmpty)
    }
}
