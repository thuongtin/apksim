import Foundation
@testable import ManagerCore
import Testing
@testable import ApksimManager

/// Keeps what the app would, for one test.
final class SomeSettings: UserDefaults {
    private var kept: [String: Any] = [:]
    override func data(forKey key: String) -> Data? { kept[key] as? Data }
    override func set(_ value: Any?, forKey key: String) { kept[key] = value }
}

/// Keeps nothing, and reads nothing of what the app has kept on this Mac.
final class NoSettings: UserDefaults {
    override func data(forKey key: String) -> Data? { nil }
    override func set(_ value: Any?, forKey key: String) {}
}

/// Closed Android emulators, all called "Quay". It answers for each what `refusals` says, nothing for those in
/// `unsaid`, or fails as a whole. What it is told to create it makes, but for the APKs in `refusals`.
@MainActor final class Refusing: Backend {
    let apps: [AppInfo] = []
    var rows: [String: Row] = [:], refusals: [String: String] = [:], broken: String?, unsaid: Set<String> = []
    /// While true, `create` does not answer.
    var isHeld = false
    /// The instances that `setAPK` does not answer for now.
    var heldAPKs: Set<String> = []
    /// While `setAPK` copies, those who watch are told that the instance opens, as an apksim did that took a copying for a launch.
    var seemsOpen = false
    /// The same for `backup`.
    var isBackupHeld = false
    /// What a restore changes on disk.
    var restoring: () -> Void = {}
    /// The reason that goes with a refusal that has a name.
    var codes: [String: String] = [:]
    /// `start` gave its browser a proxy.
    var browserProxy: Bool?
    /// What it was told to do with APKs and instances, in order.
    private(set) var log: [String] = []
    /// What its library has. Nil: an apksim from before that.
    var library: [KeptAPK]?
    /// While true, `apks` has read the library and does not answer yet.
    var isLibraryHeld = false
    private(set) var libraryReadings = 0
    /// `create` keeps a copy of each APK, as apksim does.
    var keeps = false
    /// Tells the window something that it did not do itself.
    private(set) var hear: @MainActor (Heard) -> Void = { _ in }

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
        return ids.filter { !unsaid.contains($0) }.map { Outcome(id: $0, ok: refusals[$0] == nil, error: refusals[$0], code: codes[$0]) }
    }

    func watch(_ hear: @escaping @MainActor (Heard) -> Void) {
        self.hear = hear
        hear(.event(.snapshot(Array(rows.values))))
    }
    func list(_ ids: [String]) async throws -> [Row] { ids.compactMap { rows[$0] } }
    func inspect(_ apks: [String]) async throws -> [AppFile] { [] }
    func create(_ new: [NewInstance]) async throws -> [Row] {
        while isHeld { try await Task.sleep(for: .milliseconds(5)) }
        if let why = broken ?? new.lazy.compactMap({ self.refusals[$0.apk] }).first { throw Refused(why: why) }
        return try new.map {
            var row = try Self.row("new-\($0.name)", $0.name, keeps ? Self.copy($0.apk) : $0.apk)
            if keeps { row.details!.kept = true }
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
    nonisolated static func copy(_ apk: String) -> String { "/kept\(apk)" }
    func setAPK(_ id: String, _ apk: String) async throws -> Row {
        log.append("apk \(id) \(apk)")
        while heldAPKs.contains(id) { try await Task.sleep(for: .milliseconds(5)) }
        if seemsOpen {
            let closed = rows[id]!
            var row = closed
            row.state = "opening"
            hear(.event(.changed(row)))
            try await Task.sleep(for: .milliseconds(10))
            hear(.event(.changed(closed)))
        }
        if let why = broken ?? refusals[id] { throw Refused(why: why, code: codes[id]) }
        (rows[id]!.details!.app.apk, rows[id]!.details!.kept) = (Self.copy(apk), true)
        return rows[id]!
    }
    func setDevice(_ id: String, _ device: String) async throws -> Row {
        log.append("device \(id) \(device)")
        if let why = broken ?? refusals[id] { throw Refused(why: why, code: codes[id]) }
        rows[id]!.details!.device = device
        return rows[id]!
    }
    func start(_ ids: [String], hidden: Bool) async throws -> [Outcome] {
        log += ids.map { "start \($0)" }
        return try answer(ids).map { Outcome(id: $0.id, ok: $0.ok, error: $0.error, code: $0.code, browserProxy: $0.ok ? browserProxy : nil) }
    }
    func stop(_ ids: [String], force: Bool) async throws -> [Outcome] { try answer(ids) }
    func delete(_ ids: [String]) async throws -> [Outcome] {
        log += ids.map { "delete \($0)" }
        let outcomes = try answer(ids)
        for outcome in outcomes where outcome.ok { rows[outcome.id] = nil }
        return outcomes
    }
    func backup(_ ids: [String]) async throws -> [Outcome] {
        log += ids.map { "backup \($0)" }
        while isBackupHeld { try await Task.sleep(for: .milliseconds(5)) }
        return try answer(ids)
    }
    func restore(_ ids: [String]) async throws -> [Outcome] {
        restoring()
        return try answer(ids)
    }
    func showWindow(port: Int) async throws {}
    func push(_ id: String, _ files: [String]) async throws -> [PushOutcome] { [] }
    func apks() async throws -> KeptAPKs {
        guard let library else { throw Refused(why: "argument command: invalid choice: 'apks' (choose from 'list')") }
        libraryReadings += 1
        while isLibraryHeld { try await Task.sleep(for: .milliseconds(5)) }
        return KeptAPKs(library)
    }
    func addAPKs(_ apks: [String]) async throws -> [KeptOutcome] {
        log += apks.map { "add \($0)" }
        return apks.map { apk in
            if let why = refusals[apk] { return KeptOutcome(apk: apk, ok: false, error: why) }
            let id = Self.id(apk), isNew = library?.contains { $0.id == id } != true
            if isNew { library = [KeptAPK(id: id, apk: Self.copy(apk), package: "dev.example.app")] + (library ?? []) }
            return KeptOutcome(apk: apk, ok: true, id: id, new: isNew)
        }
    }
    func deleteAPKs(_ ids: [String]) async throws -> [KeptOutcome] {
        log += ids.map { "forget \($0)" }
        library?.removeAll { ids.contains($0.id) && refusals[$0.id] == nil }
        return ids.map { KeptOutcome(apk: $0, ok: refusals[$0] == nil, error: refusals[$0]) }
    }
    nonisolated static func id(_ apk: String) -> String { "id of \(apk)" }
    func devices(_ arguments: [String]) async throws -> CommandOutput { throw DeviceSearchError.unsupported }
}

/// Apps to add, each with one instance.
func batches(_ names: [String]) -> [AppBatch] {
    names.map { name in
        AppBatch(app: AppInfo(id: "/\(name).apk", name: name, apk: "/\(name).apk"),
                 instances: [NewInstance(apk: "/\(name).apk", name: name, device: "galaxy-s25", tags: [])])
    }
}

@MainActor func wait(_ done: () -> Bool) async throws {
    for _ in 0..<500 where !done() { try await Task.sleep(for: .milliseconds(10)) }
    try #require(done())
}
