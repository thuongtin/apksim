import Foundation
@testable import ManagerCore
import Testing
@testable import ApksimManager

/// What the batch form has while instances are being made of the same files.
@MainActor @Suite struct ListedAppTests {
    /// The same file is dropped again while an instance is being made of it.
    @Test(arguments: [false, true]) func theFormKeepsAnAppThatIsMadeMeanwhile(keeps: Bool) async throws {
        let backend = try Refusing([])
        backend.keeps = keeps
        let store = Store(backend, NoSettings())
        let files = ["a", "b"].map { FileManager.default.temporaryDirectory.appending(path: "apksim-\(UUID())-\($0).apk") }
        for file in files { try Data(file.path.utf8).write(to: file) }
        defer { for file in files { try? FileManager.default.removeItem(at: file) } }
        var spec = BatchSpec()
        spec.appIDs = try await store.addApps(in: AppFiles(files))
        spec.deviceIDs = ["galaxy-s25"]
        let other = files[1].path
        #expect(store.listed(spec.appIDs) == spec.appIDs && spec.appIDs.contains(other))
        _ = try await store.createInstances([NewInstance(apk: files[0].path, name: "a", device: "galaxy-s25", tags: [])])
        spec.appIDs = store.listed(spec.appIDs)
        #expect(Set(spec.appIDs) == ["dev.example.app", other])
        #expect(BatchPlan(spec, store.library).batches(spec, store.library).count == 2)
        // The app once, though it was chosen as both, and nothing in the place of what is not known.
        #expect(store.listed([files[0].path, "dev.example.app", "typed"]) == ["dev.example.app", "typed"])
    }
}
