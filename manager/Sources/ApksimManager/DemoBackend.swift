import Foundation
import ManagerCore

/// `--demo`: invented instances that open and close on a timer. No process is started and no file is read or written.
@MainActor final class DemoBackend: Backend {
    let apps = SampleData.apps
    private var rows: [String: Row]
    private var hear: (@MainActor (Heard) -> Void)?
    private var rng = SeededGenerator(seed: 11)
    private var made = 0
    private var catalogue = SampleDevices()

    init(count: Int) { rows = Dictionary(uniqueKeysWithValues: SampleData.rows(count: count).map { ($0.id, $0) }) }

    func watch(_ hear: @escaping @MainActor (Heard) -> Void) {
        self.hear = hear
        hear(.event(.snapshot(Array(rows.values))))
        stats()
    }

    func list(_ ids: [String]) async throws -> [Row] { ids.isEmpty ? Array(rows.values) : ids.compactMap { rows[$0] } }

    /// The sample apps have names and no files.
    func inspect(_ apks: [String]) async throws -> [AppFile] { [] }

    func create(_ new: [NewInstance]) async throws -> [Row] {
        new.map { one in
            made += 1
            let package = apps.first { $0.apk == one.apk }?.id ?? "com.example.app"
            let row = SampleData.row(String(format: "id%09x", made), one, package: package, using: &rng)
            rows[row.id] = row
            return row
        }
    }

    func set(_ id: String, _ labels: Labels) async throws -> Row {
        guard var row = rows[id], row.details != nil else { throw Refused(why: "no instance \(id)") }
        row.details!.name = labels.name
        row.details!.category = labels.category
        row.details!.tags = labels.tags
        row.details!.note = labels.note
        row.details!.adb = labels.adb ?? row.details!.adb
        rows[id] = row
        return row
    }

    func start(_ ids: [String], hidden: Bool) async throws -> [Outcome] {
        ids.map { id in
            guard let row = rows[id], row.details?.blocked == nil else { return Outcome(id: id, ok: false, error: "proxy") }
            rows[id]!.state = "opening"
            later(.random(in: 0.9...2.2)) { [self] in
                guard rows[id]?.state == "opening" else { return }
                let taken = Set(rows.values.compactMap(\.details?.adbSerial))
                let place = SampleData.places.last { !taken.contains("emulator-\($0)") }
                SampleData.run(&rows[id]!, port: 50_000 + (Int(id.dropFirst(2), radix: 16) ?? 0) % 10_000, place: place)
                changed(id)
                stats()
            }
            return Outcome(id: id, ok: true)
        }
    }

    func stop(_ ids: [String], force: Bool) async throws -> [Outcome] {
        try await Task.sleep(for: .milliseconds(600))
        return ids.map { id in
            if Options.stuck, !force {
                return Outcome(id: id, ok: false, error: "\(id) is still open: its app did not quit (--force ends its process)")
            }
            rows[id]?.state = "stopped"
            rows[id]?.details?.port = nil
            rows[id]?.details?.pid = nil
            rows[id]?.details?.adbSerial = nil
            return Outcome(id: id, ok: true)
        }
    }

    func delete(_ ids: [String]) async throws -> [Outcome] {
        for id in ids { rows[id] = nil }
        return ids.map { Outcome(id: $0, ok: true) }
    }

    func backup(_ ids: [String]) async throws -> [Outcome] {
        try await Task.sleep(for: .milliseconds(600))
        for id in ids { rows[id]?.details?.backup = Date().timeIntervalSince1970 }
        return ids.map { Outcome(id: $0, ok: true) }
    }

    func restore(_ ids: [String]) async throws -> [Outcome] {
        try await Task.sleep(for: .milliseconds(600))
        return ids.map { Outcome(id: $0, ok: true) }
    }

    func showWindow(port: Int) async throws { throw Refused(why: "Dữ liệu mẫu không có cửa sổ nào") }

    func devices(_ arguments: [String]) async throws -> CommandOutput {
        try await Task.sleep(for: .milliseconds(arguments.first == "update" ? 2500 : 300))
        return catalogue.answer(arguments)
    }

    private func changed(_ id: String) { if let row = rows[id] { hear?(.event(.changed(row))) } }

    private func stats() {
        hear?(.event(.stats(rows.filter { $0.value.state == "running" }.mapValues { row in
            Event.Stats(memoryMB: 180 + (row.details?.port ?? 0) * 37 % 440)
        })))
    }

    private func later(_ seconds: Double, _ run: @escaping @MainActor () -> Void) {
        Task {
            try? await Task.sleep(for: .seconds(seconds))
            run()
        }
    }
}
