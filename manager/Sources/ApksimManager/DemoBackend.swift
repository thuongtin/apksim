import Foundation
import ManagerCore

/// `--demo`: invented instances that open and close on a timer. No process is started, and of files only the names count.
@MainActor final class DemoBackend: Backend {
    let apps = SampleData.apps
    private var rows: [String: Row]
    private var hear: (@MainActor (Heard) -> Void)?
    private var rng = SeededGenerator(seed: 11)
    private var made = 0
    /// Whether a stop without force leaves an instance open (`--stuck`).
    var stuck = Options.stuck
    private var catalogue = SampleDevices()
    private var library: [KeptAPK]

    init(count: Int) {
        rows = Dictionary(uniqueKeysWithValues: SampleData.rows(count: count).map { ($0.id, $0) })
        library = SampleData.apks()
    }

    func apks() async throws -> KeptAPKs {
        try await Task.sleep(for: .milliseconds(120))
        return KeptAPKs(library.sorted { $0.used > $1.used })
    }

    func addAPKs(_ apks: [String]) async throws -> [KeptOutcome] {
        try await Task.sleep(for: .milliseconds(500))
        return try await inspect(apks).map { file in
            guard file.error == nil else { return KeptOutcome(apk: file.apk, ok: false, error: file.error) }
            let (id, new) = keep(file.apk)
            return KeptOutcome(apk: file.apk, ok: true, id: id, new: new)
        }
    }

    func deleteAPKs(_ ids: [String]) async throws -> [KeptOutcome] {
        try await Task.sleep(for: .milliseconds(400))
        return ids.map { id in
            let users = rows.values.filter { row in library.contains { $0.id == id && $0.apk == row.details?.app.apk } }.map(\.id).sorted()
            guard users.isEmpty else { return KeptOutcome(apk: id, ok: false, error: "instances use it: \(users.joined(separator: ", "))") }
            library.removeAll { $0.id == id }
            return KeptOutcome(apk: id, ok: true, id: id)
        }
    }

    /// Of a sample file its path is the copy too.
    private func keep(_ apk: String) -> (id: String, new: Bool) {
        if let at = library.firstIndex(where: { $0.apk == apk }) {
            library[at].used = Date().timeIntervalSince1970
            return (library[at].id, false)
        }
        let package = package(apk)
        library.append(SampleData.apk(apk, package: package, label: package.split(separator: ".").last!.capitalized, version: "1.0", days: 0))
        return (library.last!.id, true)
    }

    func watch(_ hear: @escaping @MainActor (Heard) -> Void) {
        self.hear = hear
        hear(.event(.snapshot(Array(rows.values))))
        stats()
    }

    func list(_ ids: [String]) async throws -> [Row] { ids.isEmpty ? Array(rows.values) : ids.compactMap { rows[$0] } }

    /// The sample apps have names and no files. For what is dropped on it the names say what apksim would read in it:
    /// `lotus-base.apk` and `lotus-config.vi.apk` are of one app, and `broken.apk` cannot be read.
    func inspect(_ apks: [String]) async throws -> [AppFile] {
        try await Task.sleep(for: .milliseconds(250))
        return apks.filter { path in !apps.contains { $0.apk == path } }.map { path in
            var file = AppFile(apk: path, package: package(path)), folder: ObjCBool = false
            if !FileManager.default.fileExists(atPath: path, isDirectory: &folder) {
                file.error = "no such file: \(path)"
            } else if folder.boolValue {
                let parts = ((try? FileManager.default.contentsOfDirectory(atPath: path)) ?? []).filter { $0.hasSuffix(".apk") }
                let bases = parts.filter { !$0.contains("-config") }
                if let base = bases.first { file.package = package(base) }
                if bases.count != 1 {
                    let why = bases.isEmpty ? "no base APK in it (every APK is a split)" : "more than one base APK in it (\(bases[0]), \(bases[1])): one app's splits only"
                    file.error = "cannot read the APK \(path): \(why)"
                }
            } else if path.contains("broken") {
                file.error = "cannot read the APK \(path): File is not a zip file"
            }
            file.label = file.package.map { String($0.split(separator: ".").last!).capitalized }
            if file.error != nil { (file.package, file.label) = (nil, nil) }
            return file
        }
    }

    private func package(_ path: String) -> String {
        let name = URL(filePath: path).deletingPathExtension().lastPathComponent
        return "com.example." + (name.split(separator: "-").first.map(String.init) ?? name).lowercased()
    }

    func create(_ new: [NewInstance]) async throws -> [Row] {
        try await Task.sleep(for: .milliseconds(700))
        if let bad = new.first(where: { $0.apk.contains("broken") }) {
            throw Refused(why: "instance 1 of \(new.count): cannot read the APK \(bad.apk): File is not a zip file")
        }
        return new.map { one in
            made += 1
            let package = apps.first { $0.apk == one.apk }?.id ?? package(one.apk)
            let row = SampleData.row(String(format: "id%09x", made), one, package: package, using: &rng)
            rows[row.id] = row
            _ = keep(one.apk)
            rows[row.id]!.details!.kept = true
            return rows[row.id]!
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

    func setAPK(_ id: String, _ apk: String) async throws -> Row {
        try await Task.sleep(for: .milliseconds(500))
        guard let app = rows[id]?.details?.app else { throw Refused(why: "no instance \(id)") }
        guard package(apk) == app.package else { throw Refused(why: "\(id): that APK is another app: \(package(apk)), not \(app.package)", code: "other-app") }
        _ = keep(apk)
        rows[id]!.details!.app = Row.App(package: app.package, apk: apk, file: URL(filePath: apk).lastPathComponent)
        return rows[id]!
    }

    func setDevice(_ id: String, _ device: String) async throws -> Row {
        guard var row = rows[id], row.details != nil else { throw Refused(why: "no instance \(id)") }
        guard row.state == "stopped" || row.state == "failed" else { throw Refused(why: "\(id) is open: stop it first", code: "open") }
        row.details!.device = device
        rows[id] = row
        return row
    }

    /// One from a file in a folder named `lost` has none, as when an apksim from before it kept copies made it.
    func start(_ ids: [String], hidden: Bool) async throws -> [Outcome] {
        ids.map { id in
            guard let row = rows[id], row.details?.blocked == nil else { return Outcome(id: id, ok: false, error: "proxy") }
            if let apk = row.details?.app.apk, apk.contains("/lost/") {
                return Outcome(id: id, ok: false, error: "\(id): its APK is gone: \(apk)", code: "no-apk")
            }
            rows[id]!.state = "opening"
            later(.random(in: 0.9...2.2)) { [self] in
                guard rows[id]?.state == "opening" else { return }
                let taken = Set(rows.values.compactMap(\.details?.adbSerial))
                let place = SampleData.places.last { !taken.contains("emulator-\($0)") }
                SampleData.run(&rows[id]!, port: 50_000 + (Int(id.dropFirst(2), radix: 16) ?? 0) % 10_000, place: place)
                changed(id)
                stats()
                if row.details!.app.apk.contains("crash") { later(2) { [self] in crash(id) } }
            }
            return Outcome(id: id, ok: true)
        }
    }

    /// What an app from a file named `crash...` does soon after it has opened. An Android stays on without it.
    private func crash(_ id: String) {
        guard rows[id]?.state == "running" else { return }
        if rows[id]!.details!.kind == nil { SampleData.crash(&rows[id]!, code: 10) } else { rows[id]!.details!.stage = "unopened" }
        changed(id)
    }

    func stop(_ ids: [String], force: Bool) async throws -> [Outcome] {
        try await Task.sleep(for: .milliseconds(600))
        return ids.map { id in
            if stuck, !force {
                return Outcome(id: id, ok: false, error: "\(id) is still open: its app did not quit (--force ends its process)")
            }
            rows[id]?.state = "stopped"
            rows[id]?.details?.stage = nil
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

    func push(_ id: String, _ files: [String]) async throws -> [PushOutcome] {
        try await Task.sleep(for: .milliseconds(600))
        return files.map { file in
            let kind = URL(filePath: file).pathExtension.lowercased(), name = URL(filePath: file).lastPathComponent
            guard let folder = ["mp4": "Movies", "mov": "Movies", "jpg": "Pictures", "png": "Pictures"][kind] else {
                return PushOutcome(file: file, ok: false, error: "not a picture or a video")
            }
            return PushOutcome(file: file, ok: true, to: "/sdcard/\(folder)/\(name)")
        }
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
