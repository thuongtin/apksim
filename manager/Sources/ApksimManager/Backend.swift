import Foundation
import ManagerCore

/// What the window is run by: apksim itself, or the demo's played-out copy of it. Both speak in `apksim instance`'s rows.
@MainActor protocol Backend: AnyObject {
    /// Apps this backend can name better than their packages do.
    var apps: [AppInfo] { get }

    /// Says everything there is, then every change. `hear` gets `.lost` when that stops, and a snapshot when it is back.
    func watch(_ hear: @escaping @MainActor (Heard) -> Void)
    func list(_ ids: [String]) async throws -> [Row]
    /// What these APKs say of their apps.
    func inspect(_ apks: [String]) async throws -> [AppFile]
    func create(_ new: [NewInstance]) async throws -> [Row]
    func set(_ id: String, _ labels: Labels) async throws -> Row
    /// Has a closed instance run from a copy of this APK of its app. Its own path: that file, copied now.
    func setAPK(_ id: String, _ apk: String) async throws -> Row
    /// Has a closed instance be another device, named as `create` takes it. Its data and identity stay.
    func setDevice(_ id: String, _ device: String) async throws -> Row
    /// `hidden`: they wait in the menu bar, and `showWindow` brings one out.
    func start(_ ids: [String], hidden: Bool) async throws -> [Outcome]
    func stop(_ ids: [String], force: Bool) async throws -> [Outcome]
    func delete(_ ids: [String]) async throws -> [Outcome]
    /// Pictures and videos into its storage.
    func push(_ id: String, _ files: [String]) async throws -> [PushOutcome]
    /// The data of each (an Android emulator's whole device), in place of the backup before.
    func backup(_ ids: [String]) async throws -> [Outcome]
    func restore(_ ids: [String]) async throws -> [Outcome]
    /// The library: every APK apksim keeps, whether an instance has it or not.
    func apks() async throws -> KeptAPKs
    /// Puts copies of these in it.
    func addAPKs(_ apks: [String]) async throws -> [KeptOutcome]
    /// By id. apksim keeps each that an instance has.
    func deleteAPKs(_ ids: [String]) async throws -> [KeptOutcome]
    func showWindow(port: Int) async throws
    /// `apksim devices` with these words after it; a cancelled task stops it.
    func devices(_ arguments: [String]) async throws -> CommandOutput
}

enum Heard: Sendable {
    case event(Event)
    case lost(String)
    /// apksim said something this app cannot read, so what is shown may be old.
    case unreadable(String)
}

struct Refused: Error, LocalizedError {
    /// As apksim said it.
    var why: String
    /// The reason, when it is one of those with a name.
    var code: String?
    var errorDescription: String? { code.flatMap { Fault(code: $0, why: why)?.explanation } ?? CoreWords.said(why) }
}

/// Runs `apksim instance ... --json`. Instances are apksim's own processes in their own session, so they go on when this
/// app quits, and the next one finds them in the first snapshot.
@MainActor final class ApksimBackend: Backend {
    let apps: [AppInfo] = []
    let launcher: String
    /// A `set` for each of hundreds of instances must not be hundreds of processes at once.
    private let gate = Gate(6)
    private var watcher: Thread?

    init(launcher: String) { self.launcher = launcher }

    func list(_ ids: [String]) async throws -> [Row] { try await answer(["list"] + ids) }

    func inspect(_ apks: [String]) async throws -> [AppFile] { try await answer(["inspect"] + apks) }

    func create(_ new: [NewInstance]) async throws -> [Row] {
        try await answer(["create"], input: JSONEncoder().encode(new))
    }

    func set(_ id: String, _ labels: Labels) async throws -> Row { try await answer(["set", id] + labels.arguments) }

    func setAPK(_ id: String, _ apk: String) async throws -> Row { try await answer(["set", id, "--apk", apk]) }

    func setDevice(_ id: String, _ device: String) async throws -> Row { try await answer(["set", id, "--device", device]) }

    func start(_ ids: [String], hidden: Bool) async throws -> [Outcome] {
        // A window opens above the others and leaves the keyboard where it is: they come one by one, for seconds.
        let window = hidden ? "canvas" : Options.behind ? "background" : "nofocus"
        return try await answer(["start"] + ids + (Options.headless ? ["--headless"] : ["--window", window]))
    }

    func stop(_ ids: [String], force: Bool) async throws -> [Outcome] {
        try await answer(["stop"] + ids + (force ? ["--force"] : []))
    }

    func delete(_ ids: [String]) async throws -> [Outcome] {
        let outcomes: [Outcome] = try await answer(["delete"] + ids + ["--yes"])
        return outcomes.map { outcome in
            var outcome = outcome
            outcome.error = outcome.error.map { Launcher.runnable($0, by: launcher) }
            return outcome
        }
    }

    func push(_ id: String, _ files: [String]) async throws -> [PushOutcome] { try await answer(["push", id] + files) }

    func backup(_ ids: [String]) async throws -> [Outcome] { try await answer(["backup"] + ids) }

    func restore(_ ids: [String]) async throws -> [Outcome] { try await answer(["restore"] + ids + ["--yes"]) }

    func apks() async throws -> KeptAPKs { try await answer(["apks"]) }

    func addAPKs(_ apks: [String]) async throws -> [KeptOutcome] { try await answer(["add-apk"] + apks) }

    func deleteAPKs(_ ids: [String]) async throws -> [KeptOutcome] { try await answer(["delete-apk"] + ids + ["--yes"]) }

    func showWindow(port: Int) async throws {
        let answer = try await Task.detached { try Loopback.ask(port, "window front") }.value
        if answer.hasPrefix("err") { throw Refused(why: answer) }
    }

    func devices(_ arguments: [String]) async throws -> CommandOutput {
        let launcher = launcher, stopper = Stopper()
        return try await withTaskCancellationHandler {
            let output = try await Task.detached { try Child.run(launcher, ["devices"] + arguments, nil, stopper) }.value
            try Task.checkCancellation()
            return output
        } onCancel: {
            stopper.stop()
        }
    }

    private func answer<T: Decodable & Sendable>(_ arguments: [String], input: Data? = nil) async throws -> T {
        await gate.enter()
        defer { Task { await gate.leave() } }
        let launcher = launcher
        let output = try await Task.detached { try Child.run(launcher, ["instance"] + arguments + ["--json"], input) }.value
        // start, stop and delete answer for each instance even when some were refused, so the answer goes before the status.
        if let value = try? JSONDecoder().decode(T.self, from: output.out) { return value }
        if let named = try? JSONDecoder().decode(NamedRefusal.self, from: output.out) {
            throw Refused(why: named.error, code: named.code)
        }
        let lines = output.error.split(separator: "\n").map(String.init)
        throw Refused(why: (lines.last ?? "apksim không trả lời").replacing(#/^apksim instance \w+: /#, with: ""))
    }

    func watch(_ hear: @escaping @MainActor (Heard) -> Void) {
        let launcher = launcher
        let thread = Thread {
            // The main queue keeps them in order.
            func say(_ heard: Heard) { DispatchQueue.main.async { MainActor.assumeIsolated { hear(heard) } } }
            while true {
                do {
                    let why = try Child.lines(launcher, ["instance", "events", "--stats", "3"]) { line in
                        do {
                            say(.event(try JSONDecoder().decode(Event.self, from: line)))
                        } catch {
                            say(.unreadable(CoreWords.unread(error)))
                        }
                    }
                    say(.lost(why))
                } catch {
                    say(.lost(error.localizedDescription))
                }
                Thread.sleep(forTimeInterval: 2)
            }
        }
        thread.name = "apksim-events"
        thread.start()
        watcher = thread
    }
}

/// Lets `limit` callers in at a time, in the order they came.
actor Gate {
    private var free: Int
    private var waiting: [CheckedContinuation<Void, Never>] = []

    init(_ limit: Int) { free = limit }

    func enter() async {
        if free > 0 { free -= 1 } else { await withCheckedContinuation { waiting.append($0) } }
    }

    func leave() {
        if waiting.isEmpty { free += 1 } else { waiting.removeFirst().resume() }
    }
}

/// Ends a child from another thread, also one that has not started yet.
private final class Stopper: @unchecked Sendable {
    private let lock = NSLock()
    private var process: Process?
    private var stopped = false

    /// Starts it, or answers false when it is no longer wanted.
    func start(_ p: Process) throws -> Bool {
        try lock.withLock {
            if !stopped {
                try p.run()
                process = p
            }
            return !stopped
        }
    }

    func stop() {
        lock.withLock {
            stopped = true
            process?.terminate()
        }
    }
}

private enum Child {
    static func make(_ launcher: String, _ arguments: [String]) -> Process {
        let p = Process()
        p.executableURL = URL(filePath: launcher)
        p.arguments = arguments
        p.environment = Launcher.environment(ProcessInfo.processInfo.environment)
        p.standardInput = FileHandle.nullDevice
        return p
    }

    /// Blocks until it ends. Its input and errors go through files: a pipe nobody reads yet would stop it, or us.
    static func run(_ launcher: String, _ arguments: [String], _ input: Data?, _ stopper: Stopper = Stopper()) throws -> CommandOutput {
        let folder = FileManager.default.temporaryDirectory.appending(path: "apksim-manager-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: false,
                                                attributes: [.posixPermissions: 0o700])
        defer { try? FileManager.default.removeItem(at: folder) }
        let p = make(launcher, arguments), out = Pipe(), errors = folder.appending(path: "err")
        try Data().write(to: errors)
        if let input {
            try input.write(to: folder.appending(path: "in"))
            p.standardInput = try FileHandle(forReadingFrom: folder.appending(path: "in"))
        }
        p.standardOutput = out
        p.standardError = try FileHandle(forWritingTo: errors)
        guard try stopper.start(p) else { throw CancellationError() }
        let answer = try out.fileHandleForReading.readToEnd() ?? Data()
        p.waitUntilExit()
        return CommandOutput(out: answer, error: (try? String(contentsOf: errors, encoding: .utf8)) ?? "", status: p.terminationStatus)
    }

    /// Hands over each line as it comes, until the child ends; answers what it said last on stderr.
    static func lines(_ launcher: String, _ arguments: [String], _ hear: (Data) -> Void) throws -> String {
        let p = make(launcher, arguments), out = Pipe(), errors = Pipe()
        p.standardOutput = out
        p.standardError = errors
        try p.run()
        var rest = Data()
        while true {
            let more = out.fileHandleForReading.availableData
            if more.isEmpty { break }
            rest.append(more)
            while let end = rest.firstIndex(of: 10) {
                hear(Data(rest[rest.startIndex..<end]))
                rest = Data(rest[rest.index(after: end)...])
            }
        }
        p.waitUntilExit()
        let said = String(decoding: errors.fileHandleForReading.availableData, as: UTF8.self)
        return said.split(separator: "\n").last.map(String.init) ?? "events đã dừng (mã \(p.terminationStatus))"
    }
}

/// One control command to one instance on this Mac.
private enum Loopback {
    static func ask(_ port: Int, _ command: String) throws -> String {
        guard let port = in_port_t(exactly: port) else { throw Refused(why: "cổng không hợp lệ") }
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { throw Refused(why: String(cString: strerror(errno))) }
        defer { close(fd) }
        var on: Int32 = 1, wait = timeval(tv_sec: 5, tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &on, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &wait, socklen_t(MemoryLayout<timeval>.size))
        var at = sockaddr_in()
        at.sin_family = sa_family_t(AF_INET)
        at.sin_port = port.bigEndian
        at.sin_addr.s_addr = inet_addr("127.0.0.1")
        let connected = withUnsafePointer(to: &at) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) }
        }
        let line = Array((command + "\n").utf8)
        guard connected == 0, write(fd, line, line.count) == line.count else { throw Refused(why: "instance không trả lời") }
        var buffer = [UInt8](repeating: 0, count: 4096)
        let n = read(fd, &buffer, buffer.count)
        guard n > 0 else { throw Refused(why: "instance không trả lời") }
        return String(decoding: buffer[..<n], as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
