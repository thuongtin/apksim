import Foundation
import Testing
@testable import ApksimManager
@testable import ManagerCore

/// A closed apksim instance becomes another device.
@MainActor @Suite struct ChangeDeviceTests {
    private let id = "i00000011aa"

    /// `Refusing` makes Android emulators, which have one device only.
    private func backend() throws -> Refusing {
        let backend = try Refusing([id])
        (backend.rows[id]!.details!.kind, backend.rows[id]!.details!.device) = (nil, "phone")
        return backend
    }

    private func store(_ backend: Refusing) -> Store { Store(backend, NoSettings(), freeMB: { 90_000 }) }

    @Test func theChosenDeviceIsSetAndShown() async throws {
        let backend = try backend(), store = store(backend)
        store.changeDevice(id, "galaxy-a56")
        try await wait { store.byID[id]?.deviceID == "galaxy-a56" }
        #expect(backend.log == ["device \(id) galaxy-a56"])
        #expect(store.notices.all.shown.map(\.title) == ["Đã đổi kiểu máy của Quay"])
    }

    @Test func aRefusalIsToldAndNothingChanges() async throws {
        let backend = try backend(), store = store(backend)
        backend.refusals[id] = "\(id) is open: stop it first"
        store.changeDevice(id, "galaxy-a56")
        try await wait { !store.failures.isEmpty }
        #expect(store.failures.map(\.title) == ["Không đổi được kiểu máy của Quay"])
        #expect(store.failures.map(\.why) == ["Đang mở, hãy dừng trước"])
        #expect(store.byID[id]?.deviceID == "phone")
    }

    @Test func neitherTheSameDeviceNorAnEmulatorIsAskedFor() async throws {
        let backend = try backend(), store = store(backend)
        store.changeDevice(id, "phone")
        let emulator = try Refusing([id]), other = self.store(emulator)
        other.changeDevice(id, "galaxy-a56")
        try await Task.sleep(for: .milliseconds(100))
        #expect(backend.log.isEmpty && emulator.log.isEmpty)
    }
}
