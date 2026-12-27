import Foundation

/// What `apksim instance` answers with and is given (docs/instances.md). Unknown fields are ignored, so a newer apksim
/// can say more.
public struct Row: Codable, Hashable, Identifiable, Sendable {
    public struct App: Codable, Hashable, Sendable {
        public var package, apk: String
        /// What the file it was made from was called. nil when apksim does not know.
        public var file: String?

        public init(package: String, apk: String, file: String? = nil) { (self.package, self.apk, self.file) = (package, apk, file) }
    }
    public struct Exit: Codable, Hashable, Sendable {
        public var code: Int?
        public var reason: String?
    }

    public struct Details: Codable, Hashable, Sendable {
        public var name: String
        public var app: App
        public var device: String
        public var identity: Identity
        public var slot: String
        public var proxy: Proxy?
        public var category: String?
        public var tags: [String]
        public var note: String
        public var created: Double?
        public var opened: Double?
        public var pid: Int?
        public var port: Int?
        public var firstFrameMs: Int?
        public var exit: Exit?
        public var log: String
        public var data: String
        public var blocked: String?
        /// Whether it is opened as an adb device. nil from an apksim that does not say.
        public var adb: Bool?
        /// What `adb -s` takes while it is open.
        public var adbSerial: String?
        /// Whether it runs from a copy of its APK that apksim keeps. nil from an apksim that keeps none.
        public var kept: Bool?
        /// When its backup was made.
        public var backup: Double?
        /// `emulator` for an Android emulator; the others have none. What follows is only in an emulator's row, but `stage`
        /// while an instance of apksim's is backed up or restored.
        public var kind: String?
        /// What it is doing: `booting`, `installing`, `starting`, `backup`, `restore`; nil once its app is open.
        /// `refused` and `unopened`: Android is on without it.
        public var stage: String?
        /// Why Android did not install the app, while `stage` is `refused`.
        public var refusal: String?
        /// Whether it was opened with a window.
        public var windowed: Bool?
    }

    public var id: String
    public var state: String
    public var error: String?
    /// nil when its files cannot be read.
    public var details: Details?

    enum Keys: String, CodingKey { case id, state, error }

    public init(id: String, state: String, error: String? = nil, details: Details? = nil) {
        (self.id, self.state, self.error, self.details) = (id, state, error, details)
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Keys.self)
        id = try c.decode(String.self, forKey: .id)
        state = try c.decode(String.self, forKey: .state)
        error = try c.decodeIfPresent(String.self, forKey: .error)
        guard state != "broken" else { return }
        do {
            details = try Details(from: decoder)
        } catch {
            // One row this app cannot read is shown as such. It must not take the others of its snapshot with it.
            (state, self.error) = ("broken", CoreWords.unread(error))
        }
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: Keys.self)
        try c.encode(id, forKey: .id)
        try c.encode(state, forKey: .state)
        try c.encodeIfPresent(error, forKey: .error)
        try details?.encode(to: encoder)
    }
}

extension Instance {
    public init(_ row: Row) {
        guard let d = row.details else {
            self.init(id: row.id, name: row.id, appID: "", deviceID: "", state: .failed,
                      fault: .broken(row.error ?? ""), broken: true)
            return
        }
        let state: RunState = switch row.state {
        case "opening": .starting
        case "running": .running
        case "stopping": .stopping
        case "failed": .failed
        default: .stopped
        }
        let emulated = d.kind == NewInstance.emulator
        self.init(id: row.id, name: d.name, appID: d.app.package, apk: d.app.apk,
                  deviceID: emulated ? DeviceProfile.emulator.id : d.device, proxy: d.proxy,
                  categoryID: d.category, tags: d.tags, note: d.note, identity: d.identity, slot: d.slot, state: state,
                  fault: state != .failed ? nil : emulated ? .emulator(exitCode: d.exit?.code, reason: d.exit?.reason)
                      : Fault(exitCode: d.exit?.code, reason: d.exit?.reason),
                  created: d.created.map(Date.init(timeIntervalSince1970:)),
                  lastOpened: d.opened.map(Date.init(timeIntervalSince1970:)), pid: d.pid, controlPort: d.port,
                  firstFrameMs: d.firstFrameMs, log: d.log, data: d.data)
        blocked = blocked || d.blocked != nil
        backup = d.backup.map(Date.init(timeIntervalSince1970:))
        // An Android emulator's at any time, an apksim instance's only while its data is backed up or restored.
        stage = d.stage.map { Stage(rawValue: $0) ?? .starting }
        (adb, adbSerial, kept, apkFile) = (d.adb, d.adbSerial, d.kept, d.app.file)
        if emulated {
            (isEmulator, windowed) = (true, d.windowed ?? true)
            if stage == .refused { fault = .notInstalled(d.refusal) }
        }
    }
}

/// One line of `apksim instance events`.
public enum Event: Decodable, Sendable {
    public struct Stats: Codable, Hashable, Sendable {
        public var memoryMB: Int?
        public var cpuMs: Int?

        public init(memoryMB: Int?, cpuMs: Int? = nil) { (self.memoryMB, self.cpuMs) = (memoryMB, cpuMs) }
    }

    case snapshot([Row]), changed(Row), deleted(String), stats([String: Stats]), tick
    /// A kind this app does not know.
    case other

    enum Keys: String, CodingKey { case event, instances, instance, id }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Keys.self)
        self = switch try c.decode(String.self, forKey: .event) {
        case "snapshot": .snapshot(try c.decode([Row].self, forKey: .instances))
        case "changed": .changed(try c.decode(Row.self, forKey: .instance))
        case "deleted": .deleted(try c.decode(String.self, forKey: .id))
        case "stats": .stats(try c.decode([String: Stats].self, forKey: .instances))
        case "tick": .tick
        default: .other
        }
    }
}

/// What `start`, `stop`, `delete`, `backup` and `restore` answer for each instance.
public struct Outcome: Codable, Hashable, Sendable {
    public var id: String
    public var ok: Bool
    public var error: String?
    /// The reason, when it is one of those with a name (`Fault.init(code:why:)`).
    public var code: String?
    /// `start` gave its browser and WebViews the proxy of this app's environment, which the app's own connections do not use.
    public var browserProxy: Bool?

    public init(id: String, ok: Bool, error: String? = nil, code: String? = nil, browserProxy: Bool? = nil) {
        (self.id, self.ok, self.error, self.code, self.browserProxy) = (id, ok, error, code, browserProxy)
    }
}

/// What `create --json` answers instead of rows when it made none for a reason with a name.
public struct NamedRefusal: Codable, Hashable, Sendable { public var error, code: String }

/// One object of `create --json`'s input.
public struct NewInstance: Codable, Hashable, Sendable {
    public var apk: String
    public var name: String
    public var device: String
    public var locale: String?
    public var timezone: String?
    public var category: String?
    public var tags: [String]
    /// Sent only as false: apksim's own default is on.
    public var adb: Bool?
    /// nil: an instance apksim itself runs.
    public var kind: String?

    /// The `kind` of an Android emulator.
    public static let emulator = "emulator"
}

/// What `set` changes: an instance's labels and its adb switch, whole.
public struct Labels: Hashable, Sendable {
    public var name: String
    public var category: String?
    public var tags: [String]
    public var note: String
    /// Whether adb and the Android CLI may drive it. nil leaves it as it is.
    public var adb: Bool?

    public init(name: String, category: String? = nil, tags: [String] = [], note: String = "", adb: Bool? = nil) {
        (self.name, self.category, self.tags, self.note, self.adb) = (name, category, tags, note, adb)
    }

    /// The options of `apksim instance set`. The `=` keeps a value that begins with a dash a value.
    public var arguments: [String] {
        ["--name=\(name)", "--category=\(category ?? "")", "--note=\(note)"]
            + (tags.isEmpty ? ["--no-tags"] : tags.map { "--tag=\($0)" })
            + (adb.map { ["--adb=\($0 ? "on" : "off")"] } ?? [])
    }

    // apksim's own limits (scripts/instance.py), said here before it refuses.
    public static let longestName = 120, longestCategory = 60, longestTag = 40, mostTags = 32, longestNote = 4000
}

/// A `start` that apksim refused.
public struct Refusal: Hashable, Sendable {
    public var fault: Fault
    /// When the instance had been opened last before that `start`.
    public var opened: Date?

    public init(_ why: String, code: String? = nil, opened: Date?) {
        (fault, self.opened) = (code.flatMap { Fault(code: $0, why: why) } ?? .refused(why), opened)
    }

    /// Whether it is what to say about a row: news to a stopped or failed one, until it opens, or did and failed by itself.
    public func covers(_ row: Instance) -> Bool {
        row.state == .stopped || row.state == .failed && row.lastOpened == opened
    }
}

extension Instance {
    public var labels: Labels {
        get { Labels(name: name, category: categoryID, tags: tags, note: note, adb: adb) }
        set {
            (name, categoryID, tags, note) = (newValue.name, newValue.category, newValue.tags, newValue.note)
            adb = newValue.adb ?? adb
        }
    }
}

extension String {
    /// Without what apksim refuses in a label (`text` in scripts/instance.py): any space is a plain one, and characters
    /// that show nothing go, but for the joiners that emoji and several scripts are spelled with. `lines` keeps line
    /// ends and tabs, for a note.
    public func printable(lines: Bool = false) -> String {
        var out = String.UnicodeScalarView()
        for c in unicodeScalars {
            switch c.properties.generalCategory {
            case .control where lines && (c == "\n" || c == "\t"): out.append(c)
            case .lineSeparator, .paragraphSeparator: out.append(lines ? "\n" : " ")
            case .control: if !lines { out.append(" ") }
            case .spaceSeparator: out.append(" ")
            case .format where c == "\u{200C}" || c == "\u{200D}": out.append(c)
            case .format, .surrogate, .privateUse, .unassigned: break
            default: out.append(c)
            }
        }
        return String(out)
    }

    /// One line of at most `length` characters, as apksim takes a name, a category or a tag.
    public func label(_ length: Int = .max) -> String {
        var out = printable().trimmingCharacters(in: .whitespacesAndNewlines)
        while out.unicodeScalars.count > length { out.removeLast() }  // apksim counts code points
        return out.trimmingCharacters(in: .whitespacesAndNewlines)  // the cut may leave a space at the end, which apksim drops
    }

    /// The one of `names`, categories or tags, that this is: it, or else the first that differs only in case, in how
    /// Unicode spells a letter or in the spaces around it. Not by `folded`, which drops accents: "Ma" and "Mã" are two names.
    public func name(in names: some Sequence<String>) -> String? {
        let own = trimmingCharacters(in: .whitespacesAndNewlines), any = own.lowercased()
        var same: String?
        for name in names {
            if name == own { return name }
            if same == nil, name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == any { same = name }
        }
        return same
    }
}
